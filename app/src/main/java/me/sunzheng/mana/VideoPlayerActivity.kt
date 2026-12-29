package me.sunzheng.mana

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.media.AudioManager.STREAM_MUSIC
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.support.v4.media.MediaDescriptionCompat
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.session.MediaController
import androidx.media3.ui.PlayerView
import androidx.preference.PreferenceManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.Status
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.database.VideoFileEntity
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.core.net.v2.parseExtractorMediaSource
import me.sunzheng.mana.core.net.v2.parseMediaItem
import me.sunzheng.mana.core.net.v2.parseMediaItemWithMetadata
import me.sunzheng.mana.core.net.v2.routing.BackendDto
import me.sunzheng.mana.core.net.v2.routing.ROUTING_LOG_TAG
import me.sunzheng.mana.core.net.v2.routing.RouteResult
import me.sunzheng.mana.core.net.v2.routing.RoutingDataSource
import me.sunzheng.mana.core.net.v2.routing.RoutingPreference
import me.sunzheng.mana.core.net.v2.routing.RoutingPreferences
import me.sunzheng.mana.core.net.v2.routing.RoutingResolver
import me.sunzheng.mana.core.net.v2.showToast
import me.sunzheng.mana.core.net.v2.toUUID
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.engine.LocalPlaybackResolver
import me.sunzheng.mana.download.storage.CompletedFileVerification
import me.sunzheng.mana.download.storage.DownloadStorageManager
import me.sunzheng.mana.home.bangumi.prefersJapaneseName
import me.sunzheng.mana.ui.player.PlayerActions
import me.sunzheng.mana.ui.player.PlayerEpisode
import me.sunzheng.mana.ui.player.PlayerNode
import me.sunzheng.mana.ui.player.PlayerPanel
import me.sunzheng.mana.ui.player.PlayerRoute
import me.sunzheng.mana.ui.player.PlayerSource
import me.sunzheng.mana.ui.player.PlayerSurfaceHost
import me.sunzheng.mana.ui.player.PlayerViewModel
import me.sunzheng.mana.ui.player.formatPlayerEpisodeTitle
import me.sunzheng.mana.ui.player.resolvePlayerEpisodeName
import me.sunzheng.mana.ui.theme.ManaTheme
import me.sunzheng.mana.ui.theme.ThemeModeController
import me.sunzheng.mana.utils.HostUtil
import me.sunzheng.mana.utils.PreferenceManager.Global
import me.sunzheng.mana.videoplayer.GestureActionListener
import me.sunzheng.mana.videoplayer.GestureHandler
import me.sunzheng.mana.videoplayer.ImmersiveSystemBarsPolicy
import me.sunzheng.mana.videoplayer.ImmersiveSystemBarsStrategy
import me.sunzheng.mana.videoplayer.MediaDescriptionAdapter2
import me.sunzheng.mana.videoplayer.MediaSessionManager
import me.sunzheng.mana.videoplayer.NodeAdapter
import me.sunzheng.mana.videoplayer.NodeItem
import me.sunzheng.mana.videoplayer.PlaybackRoutingManager
import me.sunzheng.mana.videoplayer.PlaybackStateManager
import me.sunzheng.mana.videoplayer.PlayerKeepScreenOnPolicy
import me.sunzheng.mana.videoplayer.StallDetector
import me.sunzheng.mana.videoplayer.VideoPlaybackService
import me.sunzheng.mana.videoplayer.VideoPlayerConfig
import me.sunzheng.mana.videoplayer.VideoPlayerVideoModel
import me.sunzheng.mana.videoplayer.floating.AndroidOverlayPermissionHelper
import me.sunzheng.mana.videoplayer.floating.AppBackgroundTracker
import me.sunzheng.mana.videoplayer.floating.DefaultFloatingWindowPreferences
import me.sunzheng.mana.videoplayer.floating.FloatingWindowConfig
import me.sunzheng.mana.videoplayer.floating.FloatingWindowPreferences
import me.sunzheng.mana.videoplayer.floating.OverlayPermissionChecker
import me.sunzheng.mana.videoplayer.floating.PlaybackSessionSnapshot
import me.sunzheng.mana.videoplayer.gesture.GestureMath
import java.io.File
import java.util.Formatter
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named

/**
 * 播放页唯一宿主（架构 4.1：`player` 不是 `ManaNavHost` 路由）。
 *
 * T5 的迁移边界：
 * - **宿主改为 Compose**：`setContent { ManaTheme { PlayerRoute(...) } }`，控制条 / 选集 /
 *   片源 / 节点面板 / 手势浮层全部由 `ui/player` 包渲染；
 * - **播放引擎不搬家**：media3 会话、前台服务绑定、节点路由、本地优先播放、观看进度、
 *   小窗交接都留在本 Activity，只把「读 View」换成「写 [PlayerViewModel] UiState」；
 * - **surface 时序零变化**：`PlayerView` 由 Compose 提供，但 `player` 的 set / clear
 *   仍与迁移前完全同点（连接服务后 / onStart 重挂 / 允许后台小窗时 onStop 置空），
 *   见 [onSurfaceAttached] / [onHostPreStop] 与架构 12 节；
 * - **`videoplayer/floating` 11 个文件零改动**：只适配其回调契约（`FloatingSurfaceGatePlayer`
 *   的 surface 所有权闸门依赖上述时序）。
 *
 * 生命周期对应关系（旧 `VideoPlayerFragment` → 本 Activity）：
 * `onCreateView/onViewCreated` → `onCreate`（`bindObservers()` + `setup()`）；
 * `onDestroyView` → [releasePlayerSession]；`onHostPreStop` 由 [onStop] 调用。
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class VideoPlayerActivity @Inject constructor() :
    AppCompatActivity(),
    PlayerSurfaceHost,
    PlayerActions {

    companion object {
        @JvmStatic
        val KEY_POSITION_INT = VideoPlayerConfig.KEY_POSITION_INT

        @JvmStatic
        val KEY_BANGUMI_ID_STR = VideoPlayerConfig.KEY_BANGUMI_ID_STR

        @JvmStatic
        val KEY_EPISODE_ID_STR = VideoPlayerConfig.KEY_EPISODE_ID_STR

        /** 进度轮询间隔：与 UiState 的 200ms 节流同一口径，最多每 200ms 进一次 Composition。 */
        private const val PROGRESS_TICK_MS = 200L

        /** MANA-38 回退版现场诊断日志。 */
        private const val TAG = "VideoPlayerActivity"

        /** FR-6 故障转移触发类型。 */
        const val KIND_STALL = "stall"
        const val KIND_ERROR = "error"

        fun newInstance(
            context: Context,
            bangumiId: UUID,
            episodeId: UUID,
            position: Int
        ) = Bundle()
            .apply {
                putInt(KEY_POSITION_INT, position)
                putString(KEY_EPISODE_ID_STR, episodeId.toString())
                putString(KEY_BANGUMI_ID_STR, bangumiId.toString())
            }.let {
                Intent(context, VideoPlayerActivity::class.java).apply {
                    putExtras(it)
                }
            }
    }

    @Inject
    lateinit var database: AppDatabase

    @Inject
    lateinit var routingDataSource: RoutingDataSource

    @Inject
    lateinit var routingPreferences: RoutingPreferences

    @Inject
    lateinit var downloadRepository: DownloadRepository

    @Inject
    lateinit var downloadStorageManager: DownloadStorageManager

    @Inject
    @Named("downloadIo")
    lateinit var downloadIoDispatcher: CoroutineDispatcher

    @Inject
    lateinit var themeModeController: ThemeModeController

    /** 数据 / 路由层的既有 ViewModel（T5 只补 IO 调度器与进度节流，不重写其职责）。 */
    val viewModel by viewModels<VideoPlayerVideoModel>()

    /** 播放页表现层状态机（T5 新增）。 */
    val playerViewModel by viewModels<PlayerViewModel>()

    /** Compose 提供的视频表面；只在 [onSurfaceAttached] 之后非空。 */
    private var playerView: PlayerView? = null

    /** Tracks whether the host Activity is between onStart and onStop for window wake flags. */
    private var isHostStarted = false

    /** Mirrors the resolved keep-screen-on state for [PlayerRoute] / `PlayerView`. */
    private var keepScreenOnState by mutableStateOf(false)

    /** Stored so [onDestroy] can unregister it from `window.decorView` on API 24-29. */
    @Suppress("DEPRECATION")
    private var legacySystemUiVisibilityListener: View.OnSystemUiVisibilityChangeListener? = null

    /** Deferred reapplication task posted to `window.decorView`; cancelled in [onDestroy]. */
    private val reapplyImmersiveRunnable = Runnable { applyImmersiveSystemBarsIfActive() }

    /** 选集数据源：保留既有 `MediaDescriptionAdapter2` 的排序 / 去重语义，不再渲染 ListView。 */
    private var episodeAdapter: MediaDescriptionAdapter2? = null

    /** 当前片源列表（顺序与旧 `sourceList` 一致）。 */
    private var sourceItems: List<VideoFileEntity> = emptyList()

    /** 节点入口是否可用（FR-1 能力探测结果）。 */
    private var nodeSupported = false

    /** 进度轮询任务；onStop 取消，避免后台空转。 */
    private var progressTicker: Job? = null

    /** ticker 读死 controller 失败时只记一次，避免 200ms 刷屏（CR-02）。 */
    private var progressTickReadFailedLogged: Boolean = false
    private var tempCache: SimpleCache? = null
    private var dataSourceFactory: DataSource.Factory? = null

    private val floatingWindowPreferences: FloatingWindowPreferences by lazy {
        DefaultFloatingWindowPreferences(applicationContext)
    }

    private val overlayPermissionChecker: OverlayPermissionChecker by lazy {
        AndroidOverlayPermissionHelper(applicationContext)
    }

    private val mediaSessionManager: MediaSessionManager by lazy {
        MediaSessionManager(this)
    }

    /** MediaController from service. This is the only way to access the player. */
    private var mediaController: MediaController? = null

    /** 播放节点路由编排（FR-1/3/4/5/6）。会话级状态（排除集、故障转移预算）都在它内部。 */
    private val routingManager: PlaybackRoutingManager by lazy {
        PlaybackRoutingManager(
            context = this,
            dataSource = routingDataSource,
            preferences = routingPreferences,
            host = viewModel.host,
            viewModel = viewModel
        )
    }

    /** 长加载判定（FR-6）。 */
    private var stallDetector: StallDetector? = null

    /** 节点列表适配器（FR-2）：继续复用其分组 / 置灰 / 当前标记语义，视图由 Compose 渲染。 */
    private var nodeAdapter: NodeAdapter? = null

    /** 当前播放资源的 canonical URL（= HostUtil.makeUp 的结果）。 */
    private var currentCanonicalUrl: String? = null

    /** 当前 MediaDescription（Metadata 与封面都从它取）。 */
    private var currentMediaDescription: MediaDescriptionCompat? = null

    /** 已加载的封面地址，切节点时复用，避免封面丢失。 */
    private var currentArtworkUri: Uri? = null

    /**
     * 待生效的手动切源（需求方 2026-10-12 调整 FR-4）：偏好立刻写，但**正在看画面时不打断**，
     * 等下一次缓冲（或暂停/切集/出错）再真正换源；没有画面帧时直接换。
     */
    private var pendingManualSwitch: PendingManualSwitch? = null

    /** 手动换源序号：连点多个节点时只应用最后一次，过期响应直接丢弃。 */
    private var switchRequestId = 0

    /** 当前 MediaItem 是否已渲染过首帧（无画面时不需要等缓冲）。 */
    private var hasRenderedFrame = false

    private var probeStarted = false

    /** 同一次播放错误只允许跳一次反馈页（FR-6 冲突条款）。 */
    private var feedbackNavigated = false

    /** 触发故障转移的最近一次播放错误（用于失败后保留原有反馈页行为）。 */
    private var lastPlaybackError: PlaybackException? = null

    // ------------------------- T7: 本地优先播放与双阶段回退 -------------------------

    /** 会话级本地回退黑名单(绑定当前宿主生命周期, 支持 file:// 与 content:// 双协议). */
    private val localPlaybackResolver: LocalPlaybackResolver by lazy {
        LocalPlaybackResolver(
            taskLookup = { episodeId -> downloadRepository.findTask(episodeId) },
            verifier = { task -> downloadStorageManager.verifyCompletedTask(task) },
            uriResolver = { task -> downloadStorageManager.resolveCompletedUri(task) },
            onInvalidated = { episodeId, verification ->
                val deleted = verification is CompletedFileVerification.DeletedExternally
                downloadRepository.onLocalFileExternallyInvalidated(episodeId, deleted)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        showToast(R.string.download_fallback_to_online)
                    }
                }
            }
        )
    }

    /** 当前正在用本地文件播放的剧集; null 表示走在线链路. */
    private var localPlaybackEpisodeId: UUID? = null

    /** 本地文件对应的 videoFileId(用户切源时用于判断是否需要放弃本地播放). */
    private var localPlaybackVideoFileId: UUID? = null

    /** 最近一次发起本地探测的剧集, 避免同一集重复探测. */
    private var probedEpisodeId: UUID? = null

    /** 本地探测进行中: 此期间到达的在线起播先缓存, 待探针结果再决定. */
    private var localProbePending = false

    /** 本地探测序号: 切集或手动切源时旧探测结果直接丢弃. */
    private var localProbeToken = 0

    /** controller 尚未连接时缓存本地起播 Uri. */
    private var pendingLocalPlayback: Uri? = null

    /** controller 尚未连接时缓存本地起播的保位状态(如多源切回本地). */
    private var pendingLocalSwitchState: SwitchState? = null

    /** 被本地探测暂时挂起的在线起播动作. */
    private var deferredOnlineStart: (() -> Unit)? = null

    /** 本地探测期间到达的网络错误提示: 仅在确认未命中本地文件时展示. */
    private var deferredNetworkErrorToast: String? = null

    /** 最近一次拿到的在线视频源, 供本地播放失败时回退使用. */
    private var lastVideoFile: VideoFileEntity? = null

    /** 最近一次真正生效的播放地址；player 被置 IDLE 且媒体项丢失时用于恢复。 */
    private var lastPlaybackUri: Uri? = null

    /** 最近一次播放进度；IDLE 恢复时作为 prepare 的起点。 */
    private var lastKnownPositionMs: Long = 0L

    /** 用户是否从片源列表主动切源(主动切源才允许放弃本地播放或切回本地). */
    private var manualSourceSwitchRequested = false

    /**
     * 本地播放失败回退但在线源尚未返回时挂起的保位状态;
     * 待 fetchVideoFiles 返回后保位起播在线源, 仅在线源同样不可用时才跳反馈页.
     */
    private var pendingLocalFallback: PendingLocalFallback? = null

    /** 已弹出历史观看进度跳转提示的剧集, 避免本地/在线双路径重复弹出. */
    private var watchProgressShownEpisodeId: UUID? = null

    /** 是否已完成初始集定位，防止后续列表刷新把用户手动切走的剧集重置回初始集。 */
    private var hasSelectedInitialEpisode = false

    /** 当前正在观察的片源 LiveData 与观察者，切集时先摘除旧观察者避免重复回调。 */
    private var activeVideoFilesLiveData: LiveData<Resource<List<VideoFileEntity>?>>? = null
    private var activeVideoFilesObserver: Observer<Resource<List<VideoFileEntity>?>>? = null

    /** 用户点选选集起播的一次性意图（CR-01），消费后即清空，避免源刷新拉起已暂停播放。 */
    private val episodeClickAutoPlayTracker = EpisodeClickAutoPlayTracker()

    /** 最近一次因空源或错误而终止的 `fetchVideoFiles` 集 ID，用于本地探测 miss 后清理点击意图。 */
    private var videoFilesFetchTerminalEpisodeId: UUID? = null

    private data class PendingLocalFallback(
        val episodeId: UUID,
        val switchState: SwitchState,
        val error: PlaybackException
    )

    private data class PendingManualSwitch(
        val canonicalUrl: String,
        val preference: RoutingPreference,
        val requestId: Int,
        /** 本次选择对应展示文案（"自动（由服务器选择）" 或节点名），用于切换结果提示。 */
        val selectedLabel: String
    )

    /** Playback state manager for tracking watch progress and auto-save. */
    private var playbackStateManager: PlaybackStateManager? = null

    /** Gesture handler for brightness, volume, and seek controls. */
    private var gestureHandler: GestureHandler? = null

    /** Auto-play setting snapshot. */
    private var autoPlayEnabled: Boolean = false

    /** 返回键：面板展开时先收面板，否则交给系统 finish。 */
    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (playerViewModel.handleBack()) return
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
        }
    }

    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent?.run {
                when (action) {
                    AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                        mediaController?.let { p ->
                            if (p.isPlaying) {
                                p.pause()
                            }
                        }
                    }
                }
            }
        }
    }

    private val audioManager: AudioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    // =====================================================================================
    // 生命周期：旧 Fragment 的 onCreateView / onViewCreated / onDestroyView 在这里合流
    // =====================================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialArgs = savedInstanceState?.getBundle("args") ?: intent?.extras
        if (!hasValidSessionUuids(initialArgs)) {
            Log.w("VideoPlayerActivity", "Missing or invalid session UUID extras, finishing safely")
            finish()
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && resources.configuration.isScreenWideColorGamut) {
            window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        playerViewModel.actions = this
        setContent {
            ManaTheme(controller = themeModeController, applySystemBars = false) {
                PlayerRoute(
                    viewModel = playerViewModel,
                    surfaceHost = this@VideoPlayerActivity,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    keepScreenOn = keepScreenOnState,
                )
            }
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
        initializeDataSourceFactory()
        connectToService()
        setup()
        loadConfig()
        bindObservers()
        enterImmersiveMode()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val isRestoreFromFloating =
            intent.getBooleanExtra(FloatingWindowConfig.EXTRA_RESTORE_FROM_FLOATING, false)
        val incomingBangumiId = intent.getStringExtra(KEY_BANGUMI_ID_STR)
        val incomingEpisodeId = intent.getStringExtra(KEY_EPISODE_ID_STR)
        val currentBangumiId = viewModel.bangumiId.ifBlank {
            this.intent?.getStringExtra(KEY_BANGUMI_ID_STR)
        }
        val currentEpisodeIdStr = currentEpisodeId()?.toString()
            ?: this.intent?.getStringExtra(KEY_EPISODE_ID_STR)
        val matchedIndex = episodeAdapter?.list?.indexOfFirst { desc ->
            episodeIdOf(desc)?.toString().equals(incomingEpisodeId, ignoreCase = true)
        }?.takeIf { it >= 0 }
        when (
            val action = resolvePlayerNewIntentAction(
                isRestoreFromFloating = isRestoreFromFloating,
                currentBangumiId = currentBangumiId,
                currentEpisodeId = currentEpisodeIdStr,
                incomingBangumiId = incomingBangumiId,
                incomingEpisodeId = incomingEpisodeId,
                matchedEpisodeIndex = matchedIndex,
            )
        ) {
            PlayerNewIntentAction.Ignore -> {
                setIntent(intent)
                reapplyImmersiveSystemBars()
                updateKeepScreenOn()
            }

            is PlayerNewIntentAction.SwitchEpisodeInPlace -> {
                setIntent(intent)
                playEpisode(action.index)
                reapplyImmersiveSystemBars()
                updateKeepScreenOn()
            }

            PlayerNewIntentAction.RecreateWithNewIntent -> {
                setIntent(intent)
                recreate()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadConfig()
        reapplyImmersiveSystemBars()
        updateKeepScreenOn()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            reapplyImmersiveSystemBars()
            updateKeepScreenOn()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val locales = newConfig.locales
        val language = if (locales.isEmpty) null else locales[0].language
        playerViewModel.onAppLanguageChanged(language)
        currentMediaDescription?.let { desc ->
            playerViewModel.onTitleChanged(formatEpisodeTitleForUi(desc))
        }
    }

    override fun onStart() {
        super.onStart()
        isHostStarted = true
        updateKeepScreenOn()
        // 与迁移前一致：回到前台时若 surface 没有挂 controller 则重挂（小窗回正的关键点）。
        mediaController?.let { controller ->
            playerView?.let { view ->
                if (view.player !== controller) {
                    view.player = controller
                }
            }
        }
        startProgressTicker()
    }

    override fun onStop() {
        isHostStarted = false
        updateKeepScreenOn()
        captureLastKnownPlaybackState()
        // 顺序与迁移前 Activity.onStop → Fragment.onHostPreStop 完全一致：先释放 surface，再落进度 / 暂停。
        onHostPreStop(
            hostFinishing = isFinishing,
            hostChangingConfigurations = isChangingConfigurations
        )
        stopProgressTicker()
        runCatching { playbackStateManager?.saveNow() }
        if (!isBackgroundPlaybackEnabled()) {
            val controller = mediaController
            if (controller != null && controller.isConnected) {
                runCatching { controller.playWhenReady = false }
            }
        }
        super.onStop()
    }

    override fun finish() {
        AppBackgroundTracker.onPlayerSessionFinishing()
        super.finish()
    }

    override fun onDestroy() {
        isHostStarted = false
        updateKeepScreenOn()
        releaseImmersiveSystemBarsListeners()
        releasePlayerSession()
        if (!isChangingConfigurations) {
            AppBackgroundTracker.requestPlayerSessionRelease()
            val stopIntent = Intent(this, VideoPlaybackService::class.java)
            stopIntent.action = VideoPlaybackService.ACTION_STOP
            stopService(stopIntent)
        }
        // CR-01：actions 反向持有宿主 Activity，且 ViewModel 跨配置变更存活；销毁时先断开，
        // 避免已销毁的 Activity 留在 ViewModel 上（新实例会在 onCreate 重新注入）。
        playerViewModel.actions = null
        super.onDestroy()
    }

    // =====================================================================================
    // PlayerSurfaceHost：Compose 只提供 View，set / clear player 仍在本类
    // =====================================================================================

    override fun onSurfaceAttached(view: PlayerView) {
        playerView = view
        // 若 controller 已就绪（配置变更 / 返回前台重建视图），立刻挂上，等价于旧 onStart 的重挂。
        mediaController?.let { controller ->
            if (view.player !== controller) {
                view.player = controller
            }
        }
        reapplyImmersiveSystemBars()
        updateKeepScreenOn()
    }

    override fun onSurfaceReleased(view: PlayerView) {
        if (playerView === view) {
            playerView = null
        }
        // 与 PlayerView 从窗口分离时的清理同一语义；小窗持有 surface 时由闸门拦截（架构 12）。
        if (view.player === mediaController) {
            view.player = null
        }
    }

    override fun onSurfaceTouch(event: MotionEvent): Boolean =
        gestureHandler?.gestureDetector?.onTouchEvent(event) ?: false

    // =====================================================================================
    // PlayerActions：Compose → 引擎
    // =====================================================================================

    override fun playEpisode(index: Int) {
        val adapter = episodeAdapter ?: return
        if (index !in adapter.list.indices) return
        val targetEpisodeId = episodeIdOf(adapter.list[index])
        if (targetEpisodeId != null && targetEpisodeId == currentEpisodeId()) return
        hasSelectedInitialEpisode = true
        episodeClickAutoPlayTracker.markUserEpisodeClick(targetEpisodeId)
        viewModel.position.value = index
    }

    override fun selectSource(index: Int) {
        sourceItems.getOrNull(index)?.let { selected ->
            manualSourceSwitchRequested = true
            viewModel.videoFileLiveData.postValue(selected)
        }
    }

    override fun selectNode(index: Int) {
        val adapter = nodeAdapter ?: return
        if (index in 0 until adapter.count) {
            onNodeSelected(adapter.getItem(index))
        }
    }

    override fun seekTo(positionMs: Long) {
        runCatching { mediaController?.seekTo(positionMs.coerceAtLeast(0L)) }
        playbackStateManager?.onSeek()
        playerViewModel.onPlaybackProgress(
            positionMs = positionMs,
            durationMs = runCatching { mediaController?.duration ?: 0L }.getOrDefault(0L),
            force = true,
        )
    }

    override fun togglePlayPause() {
        playState()
    }

    override fun openFeedback() {
        val mediaId = viewModel.mediaDescritionLiveData.value?.mediaId
        if (mediaId == null) {
            showToast(R.string.compose_player_feedback_unavailable)
            return
        }
        FeedbackActivity.newInstance(
            context = this,
            episodeId = mediaId,
            videoFileId = viewModel.videoFileLiveData.value?.id?.toString()
        ).run { startActivity(this) }
    }

    // =====================================================================================
    // 播放引擎（原 VideoPlayerFragment 的逻辑；T5 只把「读写 View」替换为「写 UiState」）
    // =====================================================================================

    /** Player listener for UI updates. Stored to allow removal to prevent memory leaks. */
    private var playerListener: Player.Listener? = null

    /**
     * Flag to track if auto-play has been triggered for this page entry.
     * Reset in [bindObservers] to allow auto-play after configuration changes.
     */
    private var hasAutoPlayed = false

    private fun hasValidSessionUuids(args: Bundle?): Boolean {
        if (args == null) {
            return false
        }
        val bangumiId = args.getString(KEY_BANGUMI_ID_STR)
        val episodeId = args.getString(KEY_EPISODE_ID_STR)
        return PlaybackSessionSnapshot.isValidUuid(bangumiId) &&
            PlaybackSessionSnapshot.isValidUuid(episodeId)
    }

    /** Configures immersive system bars and registers re-hide listeners for the active SDK level. */
    private fun enterImmersiveMode() {
        when (ImmersiveSystemBarsPolicy.strategyForSdk(Build.VERSION.SDK_INT)) {
            ImmersiveSystemBarsStrategy.WINDOW_INSETS_CONTROLLER -> {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, windowInsets ->
                    if (windowInsets.isVisible(WindowInsetsCompat.Type.navigationBars()) ||
                        windowInsets.isVisible(WindowInsetsCompat.Type.statusBars())
                    ) {
                        controller.hide(WindowInsetsCompat.Type.systemBars())
                    }
                    WindowInsetsCompat.toWindowInsetsCompat(
                        view.onApplyWindowInsets(windowInsets.toWindowInsets())
                    )
                }
            }

            ImmersiveSystemBarsStrategy.LEGACY_SYSTEM_UI_FLAGS -> {
                installLegacySystemUiVisibilityListener()
            }
        }
        applyImmersiveSystemBars()
    }

    @Suppress("DEPRECATION")
    private fun installLegacySystemUiVisibilityListener() {
        if (legacySystemUiVisibilityListener != null) {
            return
        }
        val decorView = window.decorView
        val listener = View.OnSystemUiVisibilityChangeListener { visibility ->
            if (ImmersiveSystemBarsPolicy.needsLegacyReapply(
                    systemUiVisibility = visibility,
                    hasWindowFocus = hasWindowFocus(),
                    isFinishing = isFinishing,
                    isDestroyed = isDestroyed,
                )
            ) {
                decorView.removeCallbacks(reapplyImmersiveRunnable)
                decorView.post(reapplyImmersiveRunnable)
            }
        }
        legacySystemUiVisibilityListener = listener
        decorView.setOnSystemUiVisibilityChangeListener(listener)
    }

    private fun releaseImmersiveSystemBarsListeners() {
        val decorView = window?.decorView ?: return
        decorView.removeCallbacks(reapplyImmersiveRunnable)
        if (ImmersiveSystemBarsPolicy.usesWindowInsetsController(Build.VERSION.SDK_INT)) {
            ViewCompat.setOnApplyWindowInsetsListener(decorView, null)
        } else {
            @Suppress("DEPRECATION")
            decorView.setOnSystemUiVisibilityChangeListener(null)
            legacySystemUiVisibilityListener = null
        }
    }

    /** Reapplies immersive bars immediately and schedules a post-frame pass for focus handoff. */
    private fun reapplyImmersiveSystemBars() {
        if (!ImmersiveSystemBarsPolicy.isWindowAlive(
                isFinishing = isFinishing,
                isDestroyed = isDestroyed,
            )
        ) {
            return
        }
        applyImmersiveSystemBars()
        val decorView = window.decorView
        decorView.removeCallbacks(reapplyImmersiveRunnable)
        decorView.post(reapplyImmersiveRunnable)
    }

    private fun applyImmersiveSystemBarsIfActive() {
        if (!ImmersiveSystemBarsPolicy.shouldApplyImmersive(
                hasWindowFocus = hasWindowFocus(),
                isFinishing = isFinishing,
                isDestroyed = isDestroyed,
            )
        ) {
            return
        }
        applyImmersiveSystemBars()
    }

    private fun applyImmersiveSystemBars() {
        if (!ImmersiveSystemBarsPolicy.isWindowAlive(
                isFinishing = isFinishing,
                isDestroyed = isDestroyed,
            )
        ) {
            return
        }
        when (ImmersiveSystemBarsPolicy.strategyForSdk(Build.VERSION.SDK_INT)) {
            ImmersiveSystemBarsStrategy.WINDOW_INSETS_CONTROLLER -> {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }

            ImmersiveSystemBarsStrategy.LEGACY_SYSTEM_UI_FLAGS -> {
                val flags = immersiveLegacyFlags()
                @Suppress("DEPRECATION")
                run {
                    window.decorView.systemUiVisibility = flags
                    playerView?.systemUiVisibility = flags
                }
            }
        }
    }

    private fun immersiveLegacyFlags(): Int = ImmersiveSystemBarsPolicy.immersiveLegacyFlags()

    /**
     * Syncs `FLAG_KEEP_SCREEN_ON` on the host window and `PlayerView.keepScreenOn` according to
     * lifecycle and playback state so paused/idle/ended states allow system screen timeout.
     */
    private fun updateKeepScreenOn() {
        val currentWindow = window ?: return
        val controller = mediaController
        val keepScreenOn = if (controller == null) {
            false
        } else {
            runCatching {
                if (!controller.isConnected) {
                    false
                } else {
                    PlayerKeepScreenOnPolicy.shouldKeepScreenOn(
                        isHostStarted = isHostStarted,
                        isFinishing = isFinishing,
                        isDestroyed = isDestroyed,
                        isPlaying = controller.isPlaying,
                        isBuffering = controller.playbackState == Player.STATE_BUFFERING,
                        playWhenReady = controller.playWhenReady,
                        awaitingInitialAutoPlay = !hasAutoPlayed,
                    )
                }
            }.getOrDefault(false)
        }
        keepScreenOnState = keepScreenOn
        playerView?.let { view ->
            if (view.keepScreenOn != keepScreenOn) {
                view.keepScreenOn = keepScreenOn
            }
        }
        val currentFlags = currentWindow.attributes.flags
        val nextFlags = PlayerKeepScreenOnPolicy.applyKeepScreenOnFlag(currentFlags, keepScreenOn)
        if (nextFlags == currentFlags) {
            return
        }
        if (keepScreenOn) {
            currentWindow.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            currentWindow.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    @VisibleForTesting
    internal fun getMediaControllerForTesting(): MediaController? = mediaController

    @VisibleForTesting
    internal fun isPlayerViewKeepScreenOnForTesting(): Boolean? = playerView?.keepScreenOn

    @VisibleForTesting
    internal fun keepScreenOnDebugStateForTesting(): String {
        val controller = mediaController
        val flags = window?.attributes?.flags ?: 0
        val hasFlag = (flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        val controllerSummary = if (controller == null) {
            "null"
        } else {
            runCatching {
                "connected=${controller.isConnected},playing=${controller.isPlaying}," +
                    "state=${controller.playbackState},playWhenReady=${controller.playWhenReady}," +
                    "error=${controller.playerError?.errorCodeName}"
            }.getOrElse { "err=${it.javaClass.simpleName}" }
        }
        return "lifecycle=${lifecycle.currentState},isHostStarted=$isHostStarted," +
            "isFinishing=$isFinishing,isDestroyed=$isDestroyed," +
            "hasAutoPlayed=$hasAutoPlayed,keepScreenOnState=$keepScreenOnState," +
            "playerViewKeepScreenOn=${playerView?.keepScreenOn},hasWindowFlag=$hasFlag," +
            "flags=0x${Integer.toHexString(flags)},controller={$controllerSummary}"
    }

    /** 与迁移前一致：每 200ms 采样一次播放进度，交给 UiState 做二次节流。 */
    private fun startProgressTicker() {
        stopProgressTicker()
        progressTickReadFailedLogged = false
        progressTicker = lifecycleScope.launch {
            while (isActive) {
                val controller = mediaController
                if (controller != null && controller.isConnected) {
                    // 服务 kill 到死 controller 被清空间存在窗口，4 个读取都可能抛异常；
                    // 主线程 lifecycleScope 未捕获会崩溃（CR-02）。
                    runCatching {
                        val rawDuration = controller.duration
                        val duration = if (rawDuration == C.TIME_UNSET) 0L else rawDuration
                        val position = controller.currentPosition.coerceAtLeast(0L)
                        lastKnownPositionMs = position
                        val isPlaying = controller.isPlaying
                        val isBuffering = controller.playbackState == Player.STATE_BUFFERING
                        updateKeepScreenOn()
                        // 数据层先按 ≥200ms 节流（VideoPlayerVideoModel.progressThrottle），
                        // 只有真正需要刷新时才写表现层 UiState，避免无效重组。
                        if (viewModel.publishProgress(
                                positionMs = position,
                                durationMs = duration,
                                isPlaying = isPlaying,
                                isBuffering = isBuffering,
                            )
                        ) {
                            playerViewModel.onPlaybackProgress(
                                positionMs = position,
                                durationMs = duration.coerceAtLeast(0L),
                                force = true,
                            )
                            playerViewModel.onPlaybackState(
                                isPlaying = isPlaying,
                                isBuffering = isBuffering,
                            )
                        }
                    }.onSuccess {
                        progressTickReadFailedLogged = false
                    }.onFailure { error ->
                        if (!progressTickReadFailedLogged) {
                            progressTickReadFailedLogged = true
                            Log.w(TAG, "progress tick skipped: player connection is gone", error)
                        }
                    }
                }
                delay(PROGRESS_TICK_MS)
            }
        }
    }

    private fun stopProgressTicker() {
        progressTicker?.cancel()
        progressTicker = null
    }

    /**
     * Checks if background playback is enabled in user preferences.
     * @return true if background playback is enabled, false otherwise (default)
     */
    private fun isBackgroundPlaybackEnabled(): Boolean =
        PreferenceManager.getDefaultSharedPreferences(this)
            .getBoolean(getString(R.string.pref_key_background_playback), false)

    /**
     * 宿主进入后台：允许后台播放且开启小窗时，**在 onStop 这一刻**把 player 置空，
     * 把小窗需要的 surface 所有权交给 `FloatingSurfaceGatePlayer` 闸门。时序与迁移前一致。
     */
    internal fun onHostPreStop(hostFinishing: Boolean, hostChangingConfigurations: Boolean) {
        if (!isBackgroundPlaybackEnabled() || hostFinishing || hostChangingConfigurations) {
            return
        }
        val canDraw = overlayPermissionChecker.canDrawOverlays()
        if (floatingWindowPreferences.isEffectiveFloatingWindowEnabled(canDraw)) {
            playerView?.player = null
        }
    }

    private fun reportActiveSessionSnapshot(
        bangumiId: String?,
        episodeId: String?,
        position: Int
    ) {
        val snapshot = PlaybackSessionSnapshot(
            bangumiId = bangumiId.orEmpty(),
            episodeId = episodeId.orEmpty(),
            position = position.coerceAtLeast(0)
        )
        if (snapshot.isValid()) {
            AppBackgroundTracker.onPlayerSessionActive(snapshot)
        }
    }

    /** 历史观看进度提示：文案与迁移前一致（`text_seekto` + 时间格式化）。 */
    private fun showWatchprogress(entity: WatchProgressEntity) {
        val convert = entity.lastWatchPosition * 1000
        val text = String.format(
            getString(R.string.text_seekto),
            Util.getStringForTime(
                StringBuilder(),
                Formatter(StringBuilder(), Locale.getDefault()),
                convert.toLong()
            )
        )
        playerViewModel.showWatchProgressPrompt(text, convert.toLong())
        viewModel.watchProgressLiveData?.postValue(entity)
    }

    private fun currentAppLanguage(): String? {
        val locales = resources.configuration.locales
        return if (locales.isEmpty) null else locales[0].language
    }

    private fun loadConfig() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(this)
        viewModel.isJaFirst = preferences.getBoolean(getString(Global.RES_JA_FIRST_BOOL), false)
        playerViewModel.onDisplayLanguageChanged(viewModel.isJaFirst, currentAppLanguage())
        autoPlayEnabled = preferences.getBoolean(VideoPlayerConfig.PREF_KEY_AUTOPLAY, false)
    }

    /**
     * 绑定引擎侧的所有观察者（原 `onViewCreated` 去掉 View 操作后的部分）。
     * 这里只写 [PlayerViewModel] 状态，不直接触碰任何 View。
     */
    private fun bindObservers() {
        hasAutoPlayed = false
        hasSelectedInitialEpisode = false
        episodeClickAutoPlayTracker.clear()
        videoFilesFetchTerminalEpisodeId = null

        val bundle = intent.extras ?: Bundle()
        val initialBangumiId = bundle.getString(KEY_BANGUMI_ID_STR, "")
        val initialEpisodeIdRaw = bundle.getString(KEY_EPISODE_ID_STR, "")
        val initialPosition = bundle.getInt(KEY_POSITION_INT, 0)
        viewModel.bangumiId = initialBangumiId
        reportActiveSessionSnapshot(initialBangumiId, initialEpisodeIdRaw, initialPosition)

        viewModel.mediaDescritionLiveData.observe(this) { mediaDescriptionCompat ->
            currentMediaDescription = mediaDescriptionCompat
            val episodeId = episodeIdOf(mediaDescriptionCompat)
            reportActiveSessionSnapshot(
                bangumiId = viewModel.bangumiId,
                episodeId = episodeId?.toString(),
                position = viewModel.position.value ?: 0
            )
            if (episodeId != null && episodeId != probedEpisodeId) {
                probedEpisodeId = episodeId
                tryPlayLocal(episodeId, mediaDescriptionCompat)
            }
        }

        viewModel.videoFileLiveData.observe(this) { videoFile ->
            lastVideoFile = videoFile
            val isManualSwitch = manualSourceSwitchRequested
            manualSourceSwitchRequested = false
            if (isManualSwitch) {
                handleManualSourceSwitch(videoFile)
                return@observe
            }
            val targetEpisodeId = videoFile.episodeId ?: currentEpisodeId()
            val fallback = pendingLocalFallback?.takeIf {
                targetEpisodeId == null || it.episodeId == targetEpisodeId
            }
            if (fallback != null) {
                pendingLocalFallback = null
                episodeClickAutoPlayTracker.clear()
                if (!startOnlinePlayback(videoFile, fallback.switchState)) {
                    navigateToFeedback(fallback.error)
                }
                return@observe
            }
            when (val action = resolveOnlineVideoFileAction(
                tracker = episodeClickAutoPlayTracker,
                episodeId = targetEpisodeId,
                localProbePending = localProbePending,
            )) {
                OnlineVideoFileAction.DeferUntilLocalProbeFinishes -> {
                    // 本地优先探测尚未结束: 先挂起在线起播, 等探针未命中时在 lambda 内现消费点击意图
                    deferredOnlineStart = {
                        val deferredEpisodeId = videoFile.episodeId ?: currentEpisodeId()
                        val clickSwitch = consumeEpisodeClickSwitchState(
                            tracker = episodeClickAutoPlayTracker,
                            episodeId = deferredEpisodeId,
                        )
                        startOnlinePlayback(videoFile, clickSwitch)
                    }
                    return@observe
                }

                is OnlineVideoFileAction.StartNow -> {
                    startOnlinePlayback(videoFile, action.switchState)
                }
            }
        }

        // T7: 进入播放页立即探测本地已完成文件, 命中则不等任何网络请求直接起播(支持离线).
        val initialEpisodeId: UUID? = initialEpisodeIdRaw
            .takeIf { it.isNotBlank() }
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        initialEpisodeId?.let { episodeId ->
            probedEpisodeId = episodeId
            tryPlayLocal(episodeId, null)
        }

        viewModel.mediaDescritionLiveData.observe(this) { mediaDescriptionCompat ->
            updateSourceList(emptyList())
            val episodeId = episodeIdOf(mediaDescriptionCompat) ?: return@observe
            videoFilesFetchTerminalEpisodeId = null
            activeVideoFilesObserver?.let { prev ->
                activeVideoFilesLiveData?.removeObserver(prev)
            }
            val source = viewModel.fetchVideoFiles(episodeId)
            val observer = Observer<Resource<List<VideoFileEntity>?>> { result ->
                if (currentEpisodeId() != null && currentEpisodeId() != episodeId) {
                    return@Observer
                }
                when (result.code) {
                    Status.SUCCESS -> {
                        val list = result.data.orEmpty()
                        updateSourceList(list)
                        val firstSource = list.firstOrNull()
                        if (firstSource != null) {
                            videoFilesFetchTerminalEpisodeId = null
                            viewModel.videoFileLiveData.postValue(firstSource)
                        } else {
                            videoFilesFetchTerminalEpisodeId = episodeId
                            onVideoFilesFetchTerminated(
                                tracker = episodeClickAutoPlayTracker,
                                episodeId = episodeId,
                                localProbePending = localProbePending,
                                isLocalPlayback = currentPlaybackIsLocal(),
                            )
                            consumePendingFallbackOnUnavailable(episodeId)
                        }
                        lifecycleScope.launch {
                            val progress = withContext(Dispatchers.IO) {
                                viewModel.fetchWatchProgress(episodeId)
                            }
                            if (currentEpisodeId() != null && currentEpisodeId() != episodeId) {
                                return@launch
                            }
                            if (progress != null) {
                                viewModel.watchProgressLiveData?.value = progress
                                if (progress.lastWatchPosition > 0f &&
                                    watchProgressShownEpisodeId != episodeId
                                ) {
                                    watchProgressShownEpisodeId = episodeId
                                    showWatchprogress(progress)
                                }
                                playbackStateManager?.updateWatchProgressEntity(progress)
                            }
                            ensureWatchProgressTracking(mediaDescriptionCompat, progress)
                        }
                    }

                    Status.ERROR -> {
                        val cachedList = result.data.orEmpty()
                        if (cachedList.isNotEmpty()) {
                            updateSourceList(cachedList)
                            val firstSource = cachedList.first()
                            if (lastVideoFile?.episodeId != episodeId) {
                                lastVideoFile = firstSource
                            }
                            val fallback = pendingLocalFallback?.takeIf { p ->
                                p.episodeId == episodeId
                            }
                            if (fallback != null) {
                                pendingLocalFallback = null
                                episodeClickAutoPlayTracker.clearForEpisode(episodeId)
                                if (!startOnlinePlayback(firstSource, fallback.switchState)) {
                                    navigateToFeedback(fallback.error)
                                }
                            } else {
                                videoFilesFetchTerminalEpisodeId = episodeId
                                onVideoFilesFetchTerminated(
                                    tracker = episodeClickAutoPlayTracker,
                                    episodeId = episodeId,
                                    localProbePending = localProbePending,
                                    isLocalPlayback = currentPlaybackIsLocal(),
                                )
                            }
                        } else {
                            videoFilesFetchTerminalEpisodeId = episodeId
                            onVideoFilesFetchTerminated(
                                tracker = episodeClickAutoPlayTracker,
                                episodeId = episodeId,
                                localProbePending = localProbePending,
                                isLocalPlayback = currentPlaybackIsLocal(),
                            )
                            consumePendingFallbackOnUnavailable(episodeId)
                        }
                        handleNetworkErrorToast(result.message)
                    }

                    Status.LOADING -> {
                        val list = result.data.orEmpty()
                        if (list.isNotEmpty()) {
                            updateSourceList(list)
                            val firstSource = list.first()
                            if (lastVideoFile?.episodeId != episodeId) {
                                lastVideoFile = firstSource
                            }
                            val fallback = pendingLocalFallback?.takeIf { p ->
                                p.episodeId == episodeId
                            }
                            if (fallback != null) {
                                pendingLocalFallback = null
                                episodeClickAutoPlayTracker.clearForEpisode(episodeId)
                                if (!startOnlinePlayback(firstSource, fallback.switchState)) {
                                    navigateToFeedback(fallback.error)
                                }
                            } else if (!currentPlaybackIsLocal()) {
                                dataSourceFactory?.let { factory ->
                                    firstSource.parseExtractorMediaSource(
                                        viewModel.host,
                                        factory
                                    )
                                }
                                playerViewModel.onTitleChanged(
                                    formatEpisodeTitleForUi(mediaDescriptionCompat)
                                )
                            }
                        }
                    }
                }
            }
            activeVideoFilesLiveData = source
            activeVideoFilesObserver = observer
            source.observe(this, observer)
        }

        viewModel.position.observe(this) { position ->
            val adapter = episodeAdapter ?: return@observe
            val model = adapter.list.getOrNull(position) ?: return@observe
            // 当前集高亮随倒序列表的实际播放位置同步（方案 B / TC-117）。
            playerViewModel.onEpisodeIndexChanged(position)
            playerViewModel.onTitleChanged(formatEpisodeTitleForUi(model))
            viewModel.mediaDescritionLiveData.postValue(model)

            // Update tracking when episode changes
            val episodeId = episodeIdOf(model)
            reportActiveSessionSnapshot(viewModel.bangumiId, episodeId?.toString(), position)
            val progress = viewModel.watchProgressLiveData?.value
                ?.takeIf { episodeId != null && it.episodeId == episodeId }
            ensureWatchProgressTracking(model, progress)
        }

        val initEpisodeId = bundle.getString(KEY_EPISODE_ID_STR, "").toUUID()
        viewModel.fetchEpisodeList(viewModel.bangumiId.toUUID()).observe(this) { result ->
            when (result.code) {
                Status.SUCCESS, Status.LOADING -> {
                    result.data?.let { items ->
                        appendEpisode(items)
                        if (!hasSelectedInitialEpisode) {
                            findPositionByEpisodeId(initEpisodeId)
                                .takeIf { position -> position > -1 }
                                ?.run { playItem(this) }
                        }
                    }
                }

                Status.ERROR -> {
                    if (viewModel.mediaDescritionLiveData.value == null) {
                        consumePendingFallbackOnUnavailable(currentEpisodeId())
                    }
                    handleNetworkErrorToast(result.message)
                }
            }
        }

        setupNodePanel()
    }

    /** 引擎侧交互（播放 / 音量 / 亮度 / 进度）的观察者与手势接线。 */
    @OptIn(UnstableApi::class)
    private fun setup() {
        volumeControlStream = STREAM_MUSIC
        registerReceiver(
            broadcastReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        )
        viewModel.isPlaying.observe(this) {
            when (it) {
                true -> startPlay()
                false -> pausePlay()
            }
        }
        // Observe brightness changes and update UI
        viewModel.brighnessLiveData.observe(this) { applyBrightnessGesture(it) }
        viewModel.soundLiveData.observe(this) { applyVolumeGesture(it) }
        viewModel.seekPositionLiveData.observe(this) { applySeekGesture(it) }
    }

    /**
     * 亮度手势：原实现直接在观察者里算；现在数学部分统一走 [GestureMath]，
     * 结果同时写窗口属性与 Compose 浮层。
     */
    private fun applyBrightnessGesture(deltaUnit: Float?) {
        val baseRaw = currentWindowBrightnessRaw()
        val target = GestureMath.brightnessTarget(baseRaw, deltaUnit ?: 0f)
        val layoutParams = window.attributes
        layoutParams.screenBrightness = target / GestureMath.MAX_BRIGHTNESS
        window.attributes = layoutParams
        showBrightnessVal(GestureMath.brightnessPercent(target))
    }

    private fun currentWindowBrightnessRaw(): Float {
        val current = window.attributes.screenBrightness * GestureMath.MAX_BRIGHTNESS
        if (current >= 0f) return current
        return Settings.System.getInt(
            contentResolver,
            Settings.System.SCREEN_BRIGHTNESS,
            0
        ).toFloat()
    }

    /** 音量手势：档位钳制与显示倍率全部来自 [GestureMath]。 */
    private fun applyVolumeGesture(deltaUnit: Float?) {
        val max = audioManager.getStreamMaxVolume(STREAM_MUSIC)
        val target = GestureMath.volumeTarget(
            current = audioManager.getStreamVolume(STREAM_MUSIC),
            max = max,
            unit = deltaUnit ?: 0f,
        )
        audioManager.setStreamVolume(STREAM_MUSIC, target, 0)
        showVolumeVal(GestureMath.volumeDisplay(target))
    }

    /** 进度手势：一格 5s，目标位置钳制在 `0..duration`。 */
    private fun applySeekGesture(deltaUnit: Long?) {
        val player = mediaController ?: return
        // 服务断链到死 controller 被清空之间可能已不可用，手势读取前先判连接（CR-02）。
        if (!player.isConnected) return
        playerViewModel.showControls()
        val duration = player.duration.coerceAtLeast(0L)
        val target = GestureMath.seekTarget(
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = duration,
            unit = (deltaUnit ?: 0L).toFloat(),
        )
        playerViewModel.showSeekHint(target, duration)
        player.seekTo(target)
        playbackStateManager?.onSeek()
        playerViewModel.onPlaybackProgress(target, duration, force = true)
    }

    private fun showBrightnessVal(value: Int) {
        playerViewModel.showBrightnessHint(value)
    }

    private fun showVolumeVal(value: Int) {
        playerViewModel.showVolumeHint(value)
    }

    /** 一次性单击：面板展开时先收面板，否则切换控制条（与旧 `singleClick()` 一致）。 */
    private fun singleClick() {
        playerViewModel.toggleControls()
    }

    private fun playState(showDoubleTapFeedback: Boolean = false) {
        val controller = mediaController
        if (controller == null) {
            Log.d(TAG, "playState controller=null")
            val playing = playerViewModel.uiState.value.isPlaying
            playerViewModel.onPlaybackState(isPlaying = !playing, isBuffering = false)
            return
        }
        // 入口先判连接：controller 已断链（服务被真正 kill）时不能对死 controller
        // 做 playbackState / setMediaItem / prepare / seek（CR-01）。
        val connected = runCatching { controller.isConnected }.getOrDefault(false)
        Log.d(TAG, "playState controller=true connected=$connected")
        if (!connected) {
            Log.w(TAG, "playState skipped: no available playback session")
            return
        }
        val playbackState = runCatching { controller.playbackState }.getOrDefault(Player.STATE_IDLE)
        val itemCount = runCatching { controller.mediaItemCount }.getOrDefault(0)
        val playWhenReady = runCatching { controller.playWhenReady }.getOrDefault(false)
        val hasError = runCatching { controller.playerError != null }.getOrDefault(false)
        Log.d(
            TAG,
            "playState state=$playbackState items=$itemCount playWhenReady=$playWhenReady " +
                "error=$hasError connected=$connected"
        )
        // connected 不代表 player 可用：系统把服务 started 状态停掉后，controller 仍 connected，
        // 但 ExoPlayer 会进入 STATE_IDLE；只调 play() 是空操作，必须先 prepare / 恢复媒体项。
        if (playbackState == Player.STATE_IDLE || itemCount == 0 || hasError) {
            recoverPlaybackFromIdle(controller, playbackState, itemCount)
            return
        }
        if (playbackState == Player.STATE_ENDED) {
            // 已播完时点播放等于重播；不能因为 playWhenReady 仍为 true 走 pause。
            val replaySucceeded = runCatching {
                controller.seekTo(0L)
                controller.prepare()
                controller.play()
            }.isSuccess
            if (showDoubleTapFeedback) {
                val outcome = resolvePlayStateDoubleTapOutcome(
                    hasController = true,
                    isConnected = true,
                    playbackState = playbackState,
                    itemCount = itemCount,
                    hasError = hasError,
                    playWhenReady = playWhenReady,
                    isPlaying = false,
                    replaySucceeded = replaySucceeded,
                )
                if (outcome != null) {
                    emitDoubleTapFeedback(outcome)
                }
            }
            return
        }
        val isPlaying = runCatching { controller.isPlaying }.getOrDefault(false)
        val outcome = resolvePlayStateDoubleTapOutcome(
            hasController = true,
            isConnected = true,
            playbackState = playbackState,
            itemCount = itemCount,
            hasError = hasError,
            playWhenReady = playWhenReady,
            isPlaying = isPlaying,
        )
        if (outcome == false) {
            viewModel.isPlaying.postValue(false)
            if (showDoubleTapFeedback) {
                emitDoubleTapFeedback(false)
            }
            return
        }
        viewModel.isPlaying.postValue(true)
        if (showDoubleTapFeedback && outcome != null) {
            emitDoubleTapFeedback(outcome)
        }
    }

    private fun emitDoubleTapFeedback(resultPlaying: Boolean) {
        playerViewModel.showDoubleTapFeedback(resultPlaying = resultPlaying)
        playerView?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    /**
     * connected-but-IDLE / error / 空媒体项时恢复播放（MANA-38 真机证据）。
     *
     * 有媒体项：IDLE 下 `play()` 不生效，先 seek 回断点并 `prepare()`，再 `play()`。
     * 无媒体项：在线走既有 `startOnlinePlayback` 路由链路，本地沿用原 URI；都失败时保留日志。
     */
    private fun recoverPlaybackFromIdle(
        controller: MediaController,
        playbackState: Int,
        itemCount: Int
    ) {
        if (!runCatching { controller.isConnected }.getOrDefault(false)) {
            Log.w(TAG, "recover playback skipped: controller disconnected")
            return
        }
        val positionMs = runCatching { controller.currentPosition }
            .getOrDefault(lastKnownPositionMs)
            .coerceAtLeast(0L)
        lastKnownPositionMs = positionMs
        Log.d(
            TAG,
            "recover playback state=$playbackState items=$itemCount positionMs=$positionMs " +
                "hasUri=${lastPlaybackUri != null} local=${localPlaybackEpisodeId != null}"
        )
        if (itemCount > 0) {
            val duration = runCatching { controller.duration }.getOrDefault(C.TIME_UNSET)
            val target = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs
            runCatching {
                controller.seekTo(target)
                controller.prepare()
                controller.play()
            }.onFailure { error ->
                Log.e(TAG, "recover playback prepare/play failed", error)
            }
            return
        }
        val switch = SwitchState(positionMs, true)
        val uri = lastPlaybackUri
        val videoFile = lastVideoFile
        when {
            localPlaybackEpisodeId != null && uri != null -> {
                applyPlaybackUri(uri, switch, currentMediaDescription)
            }
            videoFile != null -> {
                if (!startOnlinePlayback(videoFile, switch)) {
                    uri?.let { applyPlaybackUri(it, switch, currentMediaDescription) }
                }
            }
            uri != null -> applyPlaybackUri(uri, switch, currentMediaDescription)
            else -> Log.w(TAG, "recover playback skipped: no media item and no last source")
        }
    }

    private fun captureLastKnownPlaybackState() {
        val controller = mediaController ?: return
        runCatching {
            lastKnownPositionMs = controller.currentPosition.coerceAtLeast(0L)
        }
    }

    /** 兼容旧手势回调命名（`GestureHandler` 仍然只回传格数）。 */
    private fun adjustBrightness(deltaValue: Float) {
        viewModel.brighnessLiveData.postValue(deltaValue)
    }

    private fun adjustVolume(deltaValue: Float) {
        viewModel.soundLiveData.postValue(deltaValue)
    }

    private fun seekByGesture(deltaValue: Float) {
        viewModel.seekPositionLiveData.postValue(deltaValue.toLong())
    }

    private fun startPlay() {
        runCatching {
            mediaController?.let { p ->
                // 其他路径（LiveData 观察者）起播时也兜底 IDLE；有媒体项时先 prepare。
                if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) {
                    Log.d(TAG, "startPlay: prepare IDLE player")
                    p.prepare()
                }
                p.playWhenReady = true
                p.play()
            }
        }
    }

    private fun pausePlay() {
        runCatching { mediaController?.pause() }
    }

    // ---------------------------------------------------------------- 选集 / 片源

    private fun appendEpisode(items: List<MediaDescriptionCompat>) {
        val activeEpisodeId = currentEpisodeId()
        val adapter = episodeAdapter
            ?: MediaDescriptionAdapter2(this, emptyList()).also { episodeAdapter = it }
        adapter.addAll(items)
        // 方案 B（TC-117）：恢复 `18aab06` 倒序（最新集在上，与详情页一致），
        // 并将反转与 `displayNumber` 投影合为一步，保证列表顺序与封面集号同源。
        val episodes = applyDescendingPlaylistOrder(adapter.list) { index, total, item ->
            item.toPlayerEpisode(index, total)
        }
        adapter.notifyDataSetChanged()
        val syncedIndex = if (hasSelectedInitialEpisode && activeEpisodeId != null) {
            findPositionByEpisodeId(activeEpisodeId).takeIf { it >= 0 }
        } else {
            null
        }
        playerViewModel.onEpisodesLoaded(episodes, syncedIndex ?: (viewModel.position.value ?: -1))
    }

    private fun MediaDescriptionCompat.rawEpisode(): EpisodeEntity? =
        extras?.let { BundleCompat.getParcelable(it, "raw", EpisodeEntity::class.java) }

    private fun formatEpisodeTitleForUi(description: MediaDescriptionCompat): String {
        val rawEpisode = description.rawEpisode()
        val episodeNo = rawEpisode?.episodeNo
        val name = rawEpisode?.name ?: description.subtitle?.toString()
        val nameCn = rawEpisode?.nameCn ?: description.title?.toString()
        val preferJapanese = prefersJapaneseName(currentAppLanguage(), viewModel.isJaFirst)
        val episodeName = resolvePlayerEpisodeName(
            name = name,
            nameCn = nameCn,
            preferJapanese = preferJapanese,
            episodeNo = episodeNo,
        )
        return formatPlayerEpisodeTitle(episodeNo, episodeName)
    }

    private fun MediaDescriptionCompat.toPlayerEpisode(
        index: Int,
        total: Int
    ): PlayerEpisode {
        val rawEpisode = rawEpisode()
        return createPlayerEpisode(
            index = index,
            total = total,
            mediaId = mediaId.orEmpty(),
            title = rawEpisode?.nameCn ?: title?.toString(),
            subtitle = rawEpisode?.name ?: subtitle?.toString(),
            thumbnailUrl = iconUri?.toString(),
            episodeNo = rawEpisode?.episodeNo,
        )
    }

    private fun findPositionByEpisodeId(episodeId: UUID): Int =
        episodeAdapter?.list?.indexOfFirst { episodeId.toString() == it.mediaId } ?: -1

    private fun playItem(position: Int) {
        if (position < 0) return
        hasSelectedInitialEpisode = true
        if (viewModel.position.value != position) {
            viewModel.position.postValue(position)
        }
        playerViewModel.closePanel()
    }

    private fun updateSourceList(list: List<VideoFileEntity>) {
        sourceItems = list
        playerViewModel.onSourcesLoaded(
            list.mapIndexed { index, file ->
                PlayerSource(
                    index = index,
                    id = file.id.toString(),
                    label = file.fileName ?: file.id.toString(),
                )
            }
        )
    }

    // ---------------------------------------------------------------- 面板 / 节点

    fun showControllerUI() {
        playerViewModel.showControls()
    }

    fun hideControllerUI() {
        playerViewModel.hideControls()
    }

    fun showSourceListView() {
        playerViewModel.openPanel(PlayerPanel.SOURCES)
    }

    fun showEpisodeListView() {
        playerViewModel.openPanel(PlayerPanel.EPISODES)
    }

    /** FR-2：打开节点面板（先渲染缓存，再拉取最新）。 */
    fun showNodeListView() {
        playerViewModel.openPanel(PlayerPanel.NODES)
        routingManager.publishCachedNodes()
        updateNodeMenuTitle(viewModel.currentNodeLiveData.value)
        val canonical = currentCanonicalUrl ?: return
        lifecycleScope.launch {
            val fresh = withContext(Dispatchers.IO) { routingManager.refreshBackends(canonical) }
            if (fresh == null && routingPreferences.cachedBackends() == null) {
                showToast(getString(R.string.node_list_empty))
            }
        }
    }

    private fun hideNodePanel() {
        playerViewModel.closePanel()
    }

    private fun setupNodePanel() {
        nodeAdapter = NodeAdapter(this) { item -> onNodeSelected(item) }
        viewModel.routingSupportedLiveData.observe(this) { supported ->
            // FR-1：能力 no → 隐藏入口；unknown（还没探测）保持隐藏
            nodeSupported = supported == true
            updateNodeMenuTitle(routingManager.currentBackend())
        }
        viewModel.currentNodeLiveData.observe(this) { backend ->
            updateNodeMenuTitle(backend)
        }
        viewModel.nodeListLiveData.observe(this) { items ->
            nodeAdapter?.submit(items)
            updateNodeMenuTitle(viewModel.currentNodeLiveData.value)
        }
    }

    /** 把 `NodeItem` 投影成 Compose 行；索引用于回传 `NodeAdapter.dispatchSelection`。 */
    private fun collectNodes(): List<PlayerNode> {
        val adapter = nodeAdapter ?: return emptyList()
        return (0 until adapter.count).mapNotNull { index ->
            when (val item = adapter.getItem(index)) {
                is NodeItem.Auto -> PlayerNode(
                    index = index,
                    label = getString(R.string.node_auto),
                    enabled = true,
                    current = !routingPreferences.preference().isBackend,
                )

                is NodeItem.Group -> PlayerNode(
                    index = index,
                    label = item.title,
                    enabled = false,
                    current = false,
                )

                is NodeItem.Backend -> PlayerNode(
                    index = index,
                    label = item.backend.displayLabel,
                    enabled = item.enabled,
                    current = item.isCurrent,
                )
            }
        }
    }

    /** FR-7：入口文案随状态变化（自动 / 实际节点 label）。 */
    private fun updateNodeMenuTitle(backend: BackendDto?) {
        if (!nodeSupported) {
            playerViewModel.onNodesLoaded(emptyList(), null)
            return
        }
        val state = backend?.displayLabel
            ?: routingPreferences.preference().label
            ?: getString(R.string.node_auto)
        playerViewModel.onNodesLoaded(collectNodes(), state)
    }

    // ---------------------------------------------------------------- 释放

    /**
     * 原 `onDestroyView` 的释放逻辑：解绑 controller / 监听器 / 临时缓存并停掉服务。
     * 与迁移前一致，配置变更（`isChangingConfigurations`）时不主动停服务。
     */
    @SuppressLint("WrongThread")
    private fun releasePlayerSession() {
        activeVideoFilesObserver?.let { prev ->
            activeVideoFilesLiveData?.removeObserver(prev)
        }
        activeVideoFilesObserver = null
        activeVideoFilesLiveData = null
        episodeClickAutoPlayTracker.clear()
        videoFilesFetchTerminalEpisodeId = null
        runCatching { unregisterReceiver(broadcastReceiver) }
        playbackStateManager?.release()
        playbackStateManager = null

        // L18：结束本次播放会话，内存态（排除集、预算、待恢复位置）全部丢弃
        Log.d(ROUTING_LOG_TAG, "session end reason=host-destroyed")
        stallDetector?.cancel()
        stallDetector = null
        pendingManualSwitch = null
        pendingLocalFallback = null
        pendingLocalPlayback = null
        pendingLocalSwitchState = null
        deferredOnlineStart = null
        deferredNetworkErrorToast = null
        nodeAdapter = null

        // Remove player listener to avoid memory leak
        runCatching { playerListener?.let { mediaController?.removeListener(it) } }
        playerListener = null
        mediaSessionManager.disconnect()
        mediaController = null
        updateKeepScreenOn()

        // Release tempCache to avoid SimpleCache conflicts when the host is recreated
        tempCache?.let { cache ->
            runCatching { cache.release() }
            tempCache = null
        }
        dataSourceFactory = null

        // Stop the playback service when background playback is disabled
        if (!isBackgroundPlaybackEnabled()) {
            val intent = Intent(this, VideoPlaybackService::class.java)
            intent.action = VideoPlaybackService.ACTION_STOP
            stopService(intent)
        }
    }

    private fun initializeDataSourceFactory() {
        if (dataSourceFactory == null) {
            // Use a temporary cache directory that won't conflict with the service's cache
            // Service uses: externalCacheDir/mediaCache
            // This uses: cacheDir/temp_mediaCache (different directory, no conflict)
            val tempCacheDir = File(this@VideoPlayerActivity.cacheDir, "temp_mediaCache")
            val cache = SimpleCache(
                tempCacheDir,
                LeastRecentlyUsedCacheEvictor(VideoPlayerConfig.MAX_CACHE_SIZE_BYTES),
                StandaloneDatabaseProvider(this@VideoPlayerActivity)
            )
            tempCache = cache
            dataSourceFactory = CacheDataSource.Factory()
                .setCache(cache)
                .setCacheWriteDataSinkFactory {
                    CacheDataSink.Factory()
                        .setBufferSize(VideoPlayerConfig.CACHE_BUFFER_SIZE_BYTES.toInt())
                        .createDataSink()
                }
                .setCacheReadDataSourceFactory(
                    DefaultHttpDataSource.Factory()
                        .setUserAgent(
                            Util.getUserAgent(
                                this@VideoPlayerActivity,
                                this@VideoPlayerActivity.packageName
                            )
                        )
                )
        }
    }

    /**
     * Connects to VideoPlaybackService and initializes components.
     */

    private fun connectToService() {
        mediaSessionManager.connect(
            onConnected = { controller ->
                mediaController = controller
                playerView?.player = controller

                // Initialize components that depend on player
                playbackStateManager =
                    PlaybackStateManager(controller, viewModel, this@VideoPlayerActivity)
                gestureHandler = GestureHandler(this@VideoPlayerActivity, object : GestureActionListener {
                    override fun onSingleTap() {
                        singleClick()
                    }

                    override fun onDoubleTap() {
                        playState(showDoubleTapFeedback = true)
                    }

                    override fun onBrightnessChange(deltaValue: Float) {
                        adjustBrightness(deltaValue)
                    }

                    override fun onVolumeChange(deltaValue: Float) {
                        adjustVolume(deltaValue)
                    }

                    override fun onSeekChange(deltaValue: Float) {
                        seekByGesture(deltaValue)
                    }
                })

                // Set up touch listener for gestures
                playerView?.setOnTouchListener { _, event ->
                    gestureHandler?.gestureDetector?.onTouchEvent(event) ?: false
                }

                // Set up player listeners
                setupPlayerListeners()
                updateKeepScreenOn()

                // T7: 本地探测早于 controller 连接完成时, 在这里补上 file:// 起播
                pendingLocalPlayback?.let { uri ->
                    val switchState = pendingLocalSwitchState
                    pendingLocalPlayback = null
                    pendingLocalSwitchState = null
                    if (localPlaybackEpisodeId != null) {
                        applyPlaybackUri(uri, switchState, currentMediaDescription)
                    }
                }
                if (localPlaybackEpisodeId == null) {
                    deferredOnlineStart?.let { deferred ->
                        deferredOnlineStart = null
                        deferred.invoke()
                    }
                }
                // T7: controller 就绪后补齐进度追踪(覆盖离线本地播放与快速起播场景)
                val activeDesc = currentMediaDescription ?: viewModel.mediaDescritionLiveData.value
                val activeEpisodeId = episodeIdOf(activeDesc)
                val activeProgress = viewModel.watchProgressLiveData?.value
                    ?.takeIf { activeEpisodeId != null && it.episodeId == activeEpisodeId }
                ensureWatchProgressTracking(activeDesc, activeProgress)
            },
            onError = { error ->
                Log.e(
                    "VideoPlayerFragment",
                    "Failed to connect to playback service: ${error.message}",
                    error
                )
                // Service connection is required - show error to user
                // Player is managed entirely by VideoPlaybackService
            }
        )
    }

    private fun setupPlayerListeners() {
        // Remove existing listener to avoid memory leak
        runCatching { playerListener?.let { mediaController?.removeListener(it) } }

        // FR-6：长加载判定（会话级；onDestroyView 里 cancel）
        if (stallDetector == null) {
            stallDetector = StallDetector(
                scope = this@VideoPlayerActivity.lifecycleScope,
                onSustainedStall = { elapsedMs -> onSustainedStall(elapsedMs) }
            )
        }

        playerListener = object : Player.Listener {
            var isInitialized = false
            override fun onPlaybackStateChanged(playbackState: Int) {
                super.onPlaybackStateChanged(playbackState)
                Log.d("VideoPlayerFragment", "playState:${playbackState}")
                updateKeepScreenOn()
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        stallDetector?.onBufferingStart()
                        // 待生效的手动换源：正好利用缓冲点换源，不额外打断画面
                        flushManualSwitch()
                    }

                    Player.STATE_READY -> {
                        isInitialized = true
                        stallDetector?.onReady()

                        // Auto-play on first ready state (only once per page entry)
                        if (!hasAutoPlayed) {
                            mediaController?.let { p ->
                                // Always set playWhenReady to true for auto-play
                                // This ensures playback starts automatically when player is ready
                                p.playWhenReady = true
                                Log.d(
                                    "VideoPlayerFragment",
                                    "Auto-play triggered: playWhenReady = true, isPlaying = ${p.isPlaying}"
                                )
                            }
                            hasAutoPlayed = true
                        }

                        // 首帧已渲染（决定手动换源是否需要等缓冲）+ 允许"下一次（新的）播放错误"再跳反馈页
                        hasRenderedFrame = true
                        feedbackNavigated = false
                    }

                    Player.STATE_ENDED -> {
                        stallDetector?.cancel()
                        if (!isInitialized) {
                            return
                        }
                        playbackStateManager?.saveCompleted()
                        if (autoPlayEnabled) {
                            val episodeCount = episodeAdapter?.list?.size ?: 0
                            val currentPosition = currentEpisodeId()
                                ?.let(::findPositionByEpisodeId)
                                ?.takeIf { it >= 0 }
                                ?: (viewModel.position.value ?: -1)
                            resolveNextAutoPlayPosition(
                                currentPosition = currentPosition,
                                episodeCount = episodeCount,
                            )?.let { nextPosition ->
                                playItem(nextPosition)
                            }
                        } else {
                            finish()
                        }
                    }
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                super.onPlayWhenReadyChanged(playWhenReady, reason)
                updateKeepScreenOn()
                // FR-6：用户主动暂停期间不计时
                if (playWhenReady) {
                    stallDetector?.onResumed()
                    playbackStateManager?.onResumed()
                } else {
                    stallDetector?.onPaused()
                    playbackStateManager?.onPaused()
                }
                // 暂停时换源没有可见打断 → 待生效的手动换源立刻执行
                if (!playWhenReady) flushManualSwitch()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    playbackStateManager?.onSeek()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateKeepScreenOn()
                playerViewModel.onPlaybackState(
                    isPlaying = isPlaying,
                    isBuffering = mediaController?.playbackState == Player.STATE_BUFFERING,
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                super.onPlayerError(error)
                Log.e("VideoPlayerFragment", "Playback error occurred", error)
                lastPlaybackError = error
                updateKeepScreenOn()
                // T7 / MANA-12 双阶段回退: 本地 file:// 或 content:// 播放失败(文件截断/损坏)->
                // 不跳反馈页, 异步核实并回退 Room 状态, 同时保位无缝回退在线播放 + 节点路由链路.
                if (isLocalPlaybackError()) {
                    val episodeId = localPlaybackEpisodeId ?: currentEpisodeId()
                    val failedVideoFileId = localPlaybackVideoFileId
                    episodeId?.let {
                        localPlaybackResolver.markFallback(it)
                        downloadRepository.onLocalPlaybackCorrupted(it)
                    }
                    val state = SwitchState(
                        positionMs = mediaController?.currentPosition?.coerceAtLeast(0L) ?: 0L,
                        playWhenReady = true
                    )
                    localPlaybackEpisodeId = null
                    localPlaybackVideoFileId = null
                    pendingLocalPlayback = null
                    pendingLocalSwitchState = null
                    localProbePending = false
                    deferredOnlineStart = null
                    showToast(R.string.download_fallback_to_online)
                    val videoFile = lastVideoFile?.takeIf {
                        episodeId == null || it.episodeId == null || it.episodeId == episodeId
                    }
                    if (videoFile != null) {
                        if (!startOnlinePlayback(videoFile, state)) {
                            navigateToFeedback(error)
                        }
                        return
                    }
                    if (episodeId == null) {
                        navigateToFeedback(error)
                        return
                    }
                    // lastVideoFile 未命中当前集时禁止直跳反馈页: 先查本地 Room 缓存(T3-4 已落库),
                    // 若仍未命中则挂起保位状态, 等待 fetchVideoFiles 返回后起播在线源.
                    pendingLocalFallback = PendingLocalFallback(episodeId, state, error)
                    this@VideoPlayerActivity.lifecycleScope.launch {
                        val dbFiles = withContext(downloadIoDispatcher) {
                            database.videoFileDao().queryByEpisodeId(episodeId).orEmpty()
                        }
                        val pending = pendingLocalFallback
                        if (pending == null || pending.episodeId != episodeId) return@launch
                        if (currentEpisodeId() != null && currentEpisodeId() != episodeId) {
                            pendingLocalFallback = null
                            return@launch
                        }
                        val chosen = failedVideoFileId?.let { id ->
                            dbFiles.firstOrNull { it.id == id }
                        } ?: dbFiles.firstOrNull()
                        if (chosen != null) {
                            pendingLocalFallback = null
                            lastVideoFile = chosen
                            if (!startOnlinePlayback(chosen, pending.switchState)) {
                                navigateToFeedback(pending.error)
                            }
                        }
                    }
                    return
                }
                // 有待生效的手动换源 → 用户的选择优先，直接换源（不走自动故障转移/反馈页）
                if (pendingManualSwitch != null) {
                    flushManualSwitch()
                    return
                }
                // FR-6 冲突条款：IO 类错误 + 路由可用 + 预算未用尽 → 先尝试换节点，不立刻跳反馈页
                if (isIoError(error.errorCode) &&
                    viewModel.routingSupportedLiveData.value == true &&
                    routingManager.canFailover()
                ) {
                    Log.d(
                        ROUTING_LOG_TAG,
                        "failover trigger kind=$KIND_ERROR elapsedMs=0 errorCode=${error.errorCode} " +
                            "currentBackend=${routingManager.currentBackend()?.id ?: "-"}"
                    ) // L15
                    attemptFailover(KIND_ERROR, 0L, error.errorCode)
                    return
                }
                navigateToFeedback(error)
            }
        }

        playerListener?.let { mediaController?.addListener(it) }
    }

    private fun tryPlayLocal(episodeId: UUID, mediaDescriptionCompat: MediaDescriptionCompat?) {
        val token = ++localProbeToken
        localProbePending = true
        deferredOnlineStart = null
        deferredNetworkErrorToast = null
        if (localPlaybackEpisodeId != null && localPlaybackEpisodeId != episodeId) {
            localPlaybackEpisodeId = null
            localPlaybackVideoFileId = null
            pendingLocalPlayback = null
            pendingLocalSwitchState = null
        }
        if (pendingLocalFallback != null && pendingLocalFallback?.episodeId != episodeId) {
            pendingLocalFallback = null
        }
        this@VideoPlayerActivity.lifecycleScope.launch {
            val result = withContext(downloadIoDispatcher) {
                val resolved = localPlaybackResolver.resolveLocalPlayback(episodeId)
                val progress = if (resolved != null) viewModel.fetchWatchProgress(episodeId) else null
                resolved to progress
            }
            if (token != localProbeToken) return@launch
            localProbePending = false
            val resolved = result.first
            val watchProgress = result.second
            if (resolved == null) {
                localPlaybackEpisodeId = null
                localPlaybackVideoFileId = null
                pendingLocalPlayback = null
                pendingLocalSwitchState = null
                val pendingToast = deferredNetworkErrorToast
                deferredNetworkErrorToast = null
                if (!pendingToast.isNullOrBlank()) {
                    showToast(pendingToast)
                }
                val deferred = deferredOnlineStart
                deferredOnlineStart = null
                if (deferred != null) {
                    deferred.invoke()
                } else {
                    onLocalProbeMissedWithoutDeferred(
                        tracker = episodeClickAutoPlayTracker,
                        episodeId = episodeId,
                        terminalFetchEpisodeId = videoFilesFetchTerminalEpisodeId,
                    )
                }
                return@launch
            }
            val uri = resolved.uri
            val task = resolved.task
            deferredNetworkErrorToast = null
            pendingLocalFallback = null
            localPlaybackEpisodeId = episodeId
            localPlaybackVideoFileId = task.videoFileId
            val description = mediaDescriptionCompat
                ?: currentMediaDescription?.takeIf { episodeIdOf(it) == episodeId }
                ?: task.toPlaybackMediaDescription()
            if (description != null) {
                if (episodeIdOf(currentMediaDescription) != episodeId) {
                    currentMediaDescription = description
                    playerViewModel.onTitleChanged(formatEpisodeTitleForUi(description))
                }
                if (viewModel.mediaDescritionLiveData.value == null) {
                    viewModel.mediaDescritionLiveData.value = description
                }
            }
            if (watchProgress != null) {
                viewModel.watchProgressLiveData?.value = watchProgress
                if (watchProgress.lastWatchPosition > 0f && watchProgressShownEpisodeId != episodeId) {
                    watchProgressShownEpisodeId = episodeId
                    showWatchprogress(watchProgress)
                }
                playbackStateManager?.updateWatchProgressEntity(watchProgress)
            }
            ensureWatchProgressTracking(description, watchProgress)
            val clickSwitch = consumeEpisodeClickSwitchState(
                tracker = episodeClickAutoPlayTracker,
                episodeId = episodeId,
            )
            if (mediaController != null) {
                deferredOnlineStart = null
                pendingLocalPlayback = null
                pendingLocalSwitchState = null
                applyPlaybackUri(uri, clickSwitch, description)
            } else {
                pendingLocalPlayback = uri
                pendingLocalSwitchState = clickSwitch
            }
        }
    }

    /**
     * 多源片源列表手动切源: 在 @Named("downloadIo") 后台线程校验所选片源是否命中本地已完成文件,
     * 命中则保位切回本地 file:// 或 content://, 未命中则切到在线播放链路.
     */
    private fun handleManualSourceSwitch(videoFile: VideoFileEntity) {
        episodeClickAutoPlayTracker.clear()
        val episodeId = videoFile.episodeId ?: currentEpisodeId()
        val controller = mediaController
        val switchState = if (controller != null) {
            SwitchState(
                positionMs = controller.currentPosition.coerceAtLeast(0L),
                playWhenReady = controller.playWhenReady
            )
        } else {
            null
        }
        if (episodeId == null) {
            localPlaybackEpisodeId = null
            localPlaybackVideoFileId = null
            pendingLocalPlayback = null
            pendingLocalSwitchState = null
            startOnlinePlayback(videoFile, switchState)
            return
        }
        val token = ++localProbeToken
        localProbePending = true
        deferredOnlineStart = null
        this@VideoPlayerActivity.lifecycleScope.launch {
            val localUri = withContext(downloadIoDispatcher) {
                localPlaybackResolver.resolveLocalUri(episodeId, videoFile.id)
            }
            if (token != localProbeToken) return@launch
            localProbePending = false
            if (localUri != null) {
                val alreadySameLocal =
                    localPlaybackEpisodeId == episodeId &&
                        mediaController?.currentMediaItem?.localConfiguration?.uri?.toString() ==
                        localUri.toString()
                localPlaybackEpisodeId = episodeId
                localPlaybackVideoFileId = videoFile.id
                pendingLocalFallback = null
                if (alreadySameLocal) {
                    return@launch
                }
                if (mediaController != null) {
                    pendingLocalPlayback = null
                    pendingLocalSwitchState = null
                    applyPlaybackUri(localUri, switchState, currentMediaDescription)
                } else {
                    pendingLocalPlayback = localUri
                    pendingLocalSwitchState = switchState
                }
            } else {
                localPlaybackEpisodeId = null
                localPlaybackVideoFileId = null
                pendingLocalPlayback = null
                pendingLocalSwitchState = null
                startOnlinePlayback(videoFile, switchState)
            }
        }
    }

    /**
     * 在线播放链路(由原 `videoFileLiveData` 观察逻辑抽取), 正常上网与本地回退共用.
     * @return true 表示已接管/延后起播; false 表示在线源无效无法起播.
     */
    private fun startOnlinePlayback(videoFile: VideoFileEntity, switch: SwitchState? = null): Boolean {
        if (isLocalPlaybackCurrent(videoFile)) {
            // 本地文件正在播: 自动在线链路不要覆盖 file://(本地优先)
            return true
        }
        // 切到了别的剧集: 清掉上一集的本地播放标记(新的在线链路接管)
        val targetEpisodeId = videoFile.episodeId ?: currentEpisodeId()
        if (localPlaybackEpisodeId != null && targetEpisodeId != localPlaybackEpisodeId) {
            localPlaybackEpisodeId = null
            localPlaybackVideoFileId = null
            pendingLocalPlayback = null
            pendingLocalSwitchState = null
        }
        if (mediaController == null) {
            deferredOnlineStart = { startOnlinePlayback(videoFile, switch) }
            return true
        }
        if (dataSourceFactory == null) return false

        val canonicalUri = videoFile.url?.let { url ->
            try {
                HostUtil.makeUp(viewModel.host, url).toUri()
            } catch (e: Exception) {
                Log.e("VideoPlayer", "Failed to validate video URL: $url", e)
                null
            }
        } ?: return false

        val mediaDesc = currentMediaDescription
        val canonical = routingManager.canonicalUrlOf(videoFile.url)
        if (canonical == null) {
            // FR-8 / section 11: host 空白 -> 不做路由, 保持 HostUtil 既有行为
            Log.d(ROUTING_LOG_TAG, "skip routing reason=blank-host") // L2
            applyPlaybackUri(canonicalUri, switch, mediaDesc)
            return true
        }
        if (canonical != currentCanonicalUrl) {
            // 资源变了(切集/切源): 待生效的手动换源作废, 新资源会用最新偏好重新解析
            pendingManualSwitch = null
            switchRequestId++
            hasRenderedFrame = false
        }
        currentCanonicalUrl = canonical
        // L1; canonical 变化 = 切集/切源 -> 重置排除集与故障转移预算(section 6.3)
        routingManager.startSession(canonical)
        startProbeIfNeeded(canonical)
        if (routingManager.needRoute()) { // L7
            this@VideoPlayerActivity.lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    routingManager.resolveIfNeeded(canonical)
                }
                val uri = (result as? RouteResult.Routed)?.playbackUrl?.toUri() ?: canonicalUri
                applyPlaybackUri(uri, switch, mediaDesc)
            }
        } else {
            // FR-5: auto 且正常起播 -> 直接用 canonical(与改动前一致, 不额外请求, 不加延迟)
            applyPlaybackUri(canonicalUri, switch, mediaDesc)
        }
        return true
    }

    private fun consumePendingFallbackOnUnavailable(episodeId: UUID?) {
        val pending = pendingLocalFallback ?: return
        if (episodeId == null || pending.episodeId == episodeId) {
            pendingLocalFallback = null
            navigateToFeedback(pending.error)
        }
    }

    private fun handleNetworkErrorToast(message: String?) {
        if (message.isNullOrBlank()) return
        val currentId = currentEpisodeId()
        if (localProbePending && (currentId == null || probedEpisodeId == currentId)) {
            deferredNetworkErrorToast = message
            return
        }
        if (!currentPlaybackIsLocal()) {
            showToast(message)
        }
    }

    private fun ensureWatchProgressTracking(
        mediaDescriptionCompat: MediaDescriptionCompat?,
        watchProgressEntity: WatchProgressEntity?
    ) {
        val episodeEntity =
            mediaDescriptionCompat?.extras?.getParcelable<EpisodeEntity>("raw") ?: return
        val bangumiId = episodeEntity.bangumiId?.toString()?.takeIf { it.isNotEmpty() }
            ?: viewModel.bangumiId
        if (bangumiId.isNotEmpty()) {
            viewModel.bangumiId = bangumiId
        }
        val manager = playbackStateManager ?: return
        val matchedProgress = watchProgressEntity?.takeIf { it.episodeId == episodeEntity.id }
        if (manager.getCurrentEpisodeEntity()?.id == episodeEntity.id) {
            if (matchedProgress != null) {
                manager.updateWatchProgressEntity(matchedProgress)
            }
            return
        }
        manager.stopTracking()
        manager.startTracking(
            episodeEntity = episodeEntity,
            watchProgressEntity = matchedProgress,
            bangumiId = bangumiId.takeIf { it.isNotEmpty() }
        )
    }

    /** 判定当前触发 onPlayerError 的媒体项是否为本地 file:// 或 content:// 文件. */
    private fun isLocalPlaybackError(): Boolean =
        LocalPlaybackResolver.isLocalPlaybackScheme(
            mediaController?.currentMediaItem?.localConfiguration?.uri?.scheme
        )

    /** 当前集是否处于本地播放(含本地起播等待 controller 连接与本地探测中). */
    private fun currentPlaybackIsLocal(): Boolean {
        val currentId = currentEpisodeId()
        val localId = localPlaybackEpisodeId
        if (localId != null && (currentId == null || localId == currentId)) {
            return pendingLocalPlayback != null ||
                LocalPlaybackResolver.isLocalPlaybackScheme(
                    mediaController?.currentMediaItem?.localConfiguration?.uri?.scheme
                )
        }
        if (localProbePending && (currentId == null || probedEpisodeId == currentId)) {
            return true
        }
        return false
    }

    private fun isLocalPlaybackCurrent(videoFile: VideoFileEntity): Boolean {
        val localEpisodeId = localPlaybackEpisodeId ?: return false
        val episodeId = videoFile.episodeId ?: currentEpisodeId()
        return episodeId == localEpisodeId
    }

    private fun currentEpisodeId(): UUID? =
        episodeIdOf(currentMediaDescription)
            ?: episodeIdOf(viewModel.mediaDescritionLiveData.value)
            ?: localPlaybackEpisodeId
            ?: probedEpisodeId

    private fun episodeIdOf(mediaDescriptionCompat: MediaDescriptionCompat?): UUID? =
        mediaDescriptionCompat?.mediaId?.let { raw ->
            runCatching { UUID.fromString(raw) }.getOrNull()
        }

    /** 离线从管理页进入播放页时, 用下载记录兜底构造播放项. */
    private fun DownloadTaskEntity.toPlaybackMediaDescription(): MediaDescriptionCompat {
        val episode = EpisodeEntity(
            id = episodeId,
            episodeNo = episodeNo,
            name = episodeName,
            nameCn = episodeNameCn,
            bangumiId = bangumiId
        )
        val title = if (viewModel.isJaFirst) {
            episodeName ?: episodeNameCn
        } else {
            episodeNameCn ?: episodeName
        }
        return MediaDescriptionCompat.Builder()
            .setMediaId(episodeId.toString())
            .setTitle(title)
            .setSubtitle(episodeName)
            .setExtras(Bundle().apply { putParcelable("raw", episode) })
            .build()
    }

    private fun startProbeIfNeeded(canonical: String) {
        if (probeStarted) return
        probeStarted = true
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { routingManager.probeCapability(canonical) }
            updateNodeMenuTitle(routingManager.currentBackend())
        }
    }

    /**
     * 设置播放地址：URI 未变不重载（避免重新缓冲，保持既有行为）；变了则把 [switch] 里的起始位置
     * 随 MediaItem 一起传下去，从目标位置直接起播（不再"先 0 后 seek"），并按需恢复播放/暂停态。
     */
    private fun applyPlaybackUri(
        uri: android.net.Uri,
        switch: SwitchState?,
        mediaDesc: MediaDescriptionCompat?
    ) {
        val p = mediaController ?: return
        if (!runCatching { p.isConnected }.getOrDefault(false)) {
            Log.w(TAG, "applyPlaybackUri skipped: controller disconnected")
            return
        }
        runCatching { applyPlaybackUriInternal(p, uri, switch, mediaDesc) }
            .onFailure { error -> Log.e(TAG, "applyPlaybackUri failed", error) }
    }

    private fun applyPlaybackUriInternal(
        p: MediaController,
        uri: android.net.Uri,
        switch: SwitchState?,
        mediaDesc: MediaDescriptionCompat?
    ) {
        lastPlaybackUri = uri
        val currentUri = p.currentMediaItem?.localConfiguration?.uri
        if (switch != null) {
            lastKnownPositionMs = switch.positionMs.coerceAtLeast(0L)
        } else if (currentUri?.toString() != uri.toString()) {
            lastKnownPositionMs = 0L
        }
        if (currentUri?.toString() == uri.toString()) {
            val action = resolvePlaybackUriApplyAction(
                sameUri = true,
                isIdle = p.playbackState == Player.STATE_IDLE,
                switchPositionMs = switch?.positionMs,
                switchPlayWhenReady = switch?.playWhenReady,
            )
            if (switch != null) {
                Log.d(
                    ROUTING_LOG_TAG,
                    "switch start positionMs=${switch.positionMs} playWhenReady=${switch.playWhenReady}"
                ) // L14
            }
            if (action.shouldPrepare) {
                p.prepare()
            }
            action.seekPositionMs?.let { p.seekTo(it) }
            action.targetPlayWhenReady?.let { p.playWhenReady = it }
            Log.d(
                "VideoPlayer",
                "MediaItem URI unchanged, skipping setMediaItem to avoid re-buffering. Current URI: " +
                    RoutingResolver.normalizedCacheKey(currentUri.toString())
            )
            return
        }

        val initialItem = if (mediaDesc != null) {
            uri.parseMediaItemWithMetadata(
                title = mediaDesc.title?.toString(),
                artist = mediaDesc.subtitle?.toString(),
                artworkUri = currentArtworkUri
            )
        } else {
            uri.parseMediaItem()
        }
        val action = resolvePlaybackUriApplyAction(
            sameUri = false,
            isIdle = p.playbackState == Player.STATE_IDLE,
            switchPositionMs = switch?.positionMs,
            switchPlayWhenReady = switch?.playWhenReady,
        )
        if (switch != null) {
            Log.d(
                ROUTING_LOG_TAG,
                "switch start positionMs=${switch.positionMs} playWhenReady=${switch.playWhenReady}"
            ) // L14
        }
        if (action.seekPositionMs != null) {
            p.setMediaItem(initialItem, action.seekPositionMs)
        } else {
            p.setMediaItem(initialItem)
        }
        hasRenderedFrame = false
        // 不打印签名播放地址（FR-11）：只打剔除 __mira_route 后的归一化地址
        Log.d(
            "VideoPlayer",
            "Set MediaItem (URI changed), title: ${mediaDesc?.title}, artist: ${mediaDesc?.subtitle}, " +
                "URI: ${RoutingResolver.normalizedCacheKey(uri.toString())}"
        )
        if (action.shouldPrepare) {
            p.prepare()
        }
        action.targetPlayWhenReady?.let { p.playWhenReady = it }
        Log.d("VideoPlayer", "Player prepare() called, will trigger auto-play when ready")
        loadArtworkIfNeeded(uri, mediaDesc, p)
    }

    private fun loadArtworkIfNeeded(
        uri: android.net.Uri,
        mediaDesc: MediaDescriptionCompat?,
        p: Player
    ) {
        if (mediaDesc == null) return
        val episodeEntity = mediaDesc.extras?.getParcelable<EpisodeEntity>("raw") ?: return
        val bangumiId = episodeEntity.bangumiId ?: return
        lifecycleScope.launch {
            try {
                val bangumiEntity = database.bangumiDao().queryById(bangumiId)
                Log.d(
                    "VideoPlayer",
                    "Queried BangumiEntity: ${bangumiEntity?.nameCn}, coverImage: ${bangumiEntity?.coverImage?.url}, cover: ${bangumiEntity?.cover}"
                )
                val coverUrl = bangumiEntity?.coverImage?.url ?: bangumiEntity?.cover ?: return@launch
                Log.d("VideoPlayer", "Found cover URL: $coverUrl")
                val fullCoverUrl = HostUtil.makeUp(viewModel.host, coverUrl)
                currentArtworkUri = fullCoverUrl.toUri()

                val updatedItem = uri.parseMediaItemWithMetadata(
                    title = mediaDesc.title?.toString(),
                    artist = mediaDesc.subtitle?.toString(),
                    artworkUri = fullCoverUrl.toUri()
                )
                val currentIndex = p.currentMediaItemIndex
                if (currentIndex >= 0 && currentIndex < p.mediaItemCount) {
                    p.replaceMediaItem(currentIndex, updatedItem)
                    Log.d("VideoPlayer", "Updated MediaItem with cover: $fullCoverUrl")
                } else {
                    p.setMediaItem(updatedItem)
                    Log.d("VideoPlayer", "Set MediaItem with cover: $fullCoverUrl")
                }
            } catch (e: Exception) {
                Log.w("VideoPlayer", "Failed to load Bangumi cover for notification", e)
            }
        }
    }

    /**
     * 真正执行一次手动换源（延迟策略的落点）：位置与播放态**在此刻现读**，
     * 起始位置随 MediaItem 一起交给播放器，不做"先 0 后 seek"。
     */
    private fun flushManualSwitch(pending: PendingManualSwitch? = pendingManualSwitch) {
        if (pending == null) return
        if (pending === pendingManualSwitch) pendingManualSwitch = null
        val canonical = currentCanonicalUrl
        if (canonical == null || canonical != pending.canonicalUrl) {
            // 资源已经变了（切集/切源）：本次待生效的换源作废
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                routingManager.resolveForManual(canonical, pending.preference)
            }
            // 用户又选了别的节点 → 丢弃这次过期响应
            if (pending.requestId != switchRequestId) return@launch

            val p = mediaController
            val state = SwitchState(
                positionMs = p?.currentPosition ?: 0L,
                playWhenReady = p?.playWhenReady == true
            )
            if (result is RouteResult.Routed) {
                applyPlaybackUri(
                    result.playbackUrl.toUri(),
                    state,
                    currentMediaDescription
                )
                val actual = result.backend
                if (pending.preference.isBackend && actual != null &&
                    actual.id != pending.preference.backendId
                ) {
                    // FR-3/AC-6：服务端回退 → 提示实际使用的节点
                    showToast(
                        getString(
                            R.string.node_fallback_to,
                            pending.selectedLabel,
                            actual.displayLabel
                        )
                    )
                } else {
                    showToast(
                        getString(
                            R.string.node_switched_to,
                            actual?.displayLabel ?: getString(R.string.node_auto)
                        )
                    )
                }
            } else {
                // 路由失败 → 回落 canonical，仍然保位续播（FR-8）
                applyPlaybackUri(canonical.toUri(), state, currentMediaDescription)
                showToast(getString(R.string.node_switched_to, pending.selectedLabel))
            }
            updateNodeMenuTitle(routingManager.currentBackend())
            routingManager.publishCachedNodes()
        }
    }

    private fun onNodeSelected(item: NodeItem) {
        val canonical = currentCanonicalUrl ?: return
        val selectedLabel: String
        when (item) {
            is NodeItem.Auto -> {
                routingPreferences.setAuto()
                selectedLabel = getString(R.string.node_auto)
                Log.d(ROUTING_LOG_TAG, "manual auto") // L13
            }

            is NodeItem.Backend -> {
                if (!item.enabled) return
                routingPreferences.setBackend(item.backend.id, item.backend.label)
                selectedLabel = item.backend.displayLabel
                Log.d(
                    ROUTING_LOG_TAG,
                    "manual select backendId=${item.backend.id} label=$selectedLabel"
                ) // L13
            }

            is NodeItem.Group -> return
        }
        hideNodePanel()

        val pending = PendingManualSwitch(
            canonicalUrl = canonical,
            preference = routingPreferences.preference(),
            requestId = ++switchRequestId,
            selectedLabel = selectedLabel
        )
        // G1：只有在"画面正在播且播放器处于 READY"时才值得延迟——
        // onPlaybackStateChanged 只在状态"变化"时回调（media3 源码：Called when the value ... changes），
        // 若点选时播放器已经卡在 STATE_BUFFERING，就不会再有一次"进入缓冲"的变化 → 必须当场换源。
        val controller = mediaController
        val playing = controller?.playWhenReady == true
        val ready = controller?.playbackState == Player.STATE_READY
        if (playing && hasRenderedFrame && ready) {
            // 正在看画面 → 不打断：等下一次缓冲（或暂停/切集/出错）再换源
            pendingManualSwitch = pending
        } else {
            // 没有画面帧（还没起播/黑屏）、已暂停、或已经卡在缓冲中 → 立刻换源，没有额外可见打断
            flushManualSwitch(pending)
        }
    }

    private fun onSustainedStall(elapsedMs: Long) {
        if (viewModel.routingSupportedLiveData.value != true) return
        if (!routingManager.canFailover()) {
            Log.d(
                ROUTING_LOG_TAG,
                "failover exhausted count=${routingManager.failoverCount()} action=canonical"
            ) // L17
            return
        }
        Log.d(
            ROUTING_LOG_TAG,
            "failover trigger kind=$KIND_STALL elapsedMs=$elapsedMs errorCode=0 " +
                "currentBackend=${routingManager.currentBackend()?.id ?: "-"}"
        ) // L15
        attemptFailover(KIND_STALL, elapsedMs, 0)
    }

    /** FR-6：执行一次自动故障转移（有界：每资源 10 分钟 ≤2 次、间隔 ≥30s）。 */
    private fun attemptFailover(kind: String, elapsedMs: Long, errorCode: Int) {
        val canonical = currentCanonicalUrl ?: return
        val failedBackendId = routingManager.currentBackend()?.id
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                routingManager.failover(canonical, failedBackendId)
            }
            // 触发点本身就在缓冲/出错，位置与播放态在此刻现读（L14 由 applyPlaybackUri 打）
            val p = mediaController
            val state = SwitchState(
                positionMs = p?.currentPosition ?: 0L,
                playWhenReady = p?.playWhenReady == true
            )
            when (result) {
                is RouteResult.Routed -> {
                    applyPlaybackUri(
                        result.playbackUrl.toUri(),
                        state,
                        currentMediaDescription
                    )
                    val actual = result.backend?.displayLabel ?: getString(R.string.node_auto)
                    val preferred = routingPreferences.preference()
                    if (kind == KIND_STALL && preferred.isBackend &&
                        result.backend?.id != preferred.backendId
                    ) {
                        showToast(
                            getString(
                                R.string.node_fallback_to,
                                preferred.label ?: preferred.backendId ?: "",
                                actual
                            )
                        )
                    } else {
                        showToast(getString(R.string.node_switched_to, actual))
                    }
                }

                is RouteResult.Fallback -> {
                    if (kind == KIND_ERROR) {
                        // 换节点失败 → 保留原有"跳反馈页"行为（同一次错误只跳一次，FR-6）
                        lastPlaybackError?.let { navigateToFeedback(it) }
                    } else if (currentPlaybackUrl() != canonical) {
                        // 预算用尽/失败 → 回落 canonical 播放一次后停止自动重试
                        applyPlaybackUri(
                            canonical.toUri(),
                            state,
                            currentMediaDescription
                        )
                    }
                }
            }
            updateNodeMenuTitle(routingManager.currentBackend())
            routingManager.publishCachedNodes()
        }
    }

    private fun currentPlaybackUrl(): String? =
        mediaController?.currentMediaItem?.localConfiguration?.uri?.toString()

    /** 原有反馈页跳转（同一次播放错误只跳一次）。 */
    private fun navigateToFeedback(error: PlaybackException) {
        if (feedbackNavigated) return
        feedbackNavigated = true

        // Get error information
        val errorMessage = buildString {
            append("播放器错误: ")
            append(error.message ?: "Unknown error")
            append("\n错误代码: ${error.errorCode}")
            append("\n错误名称: ${error.errorCodeName}")
            if (error.cause != null) {
                append("\n原因: ${error.cause?.message}")
            }
        }

        // Get stack trace separately
        val stackTrace = try {
            error.stackTraceToString()
        } catch (e: Exception) {
            Log.e("VideoPlayerFragment", "Failed to get stack trace", e)
            // Fallback: try to get stack trace from cause
            error.cause?.stackTraceToString() ?: "无法获取堆栈跟踪"
        }

        // Get current episode ID and video file ID
        val episodeId = viewModel.mediaDescritionLiveData.value?.mediaId
        val videoFileId = viewModel.videoFileLiveData.value?.id?.toString()

        // Open FeedbackActivity with error information
        val intent = FeedbackActivity.newInstance(
            this@VideoPlayerActivity,
            episodeId,
            videoFileId
        )
        // Add error message and stack trace as separate extras
        intent.putExtra("error_message", errorMessage)
        intent.putExtra("error_stack_trace", stackTrace)
        startActivity(intent)
    }

    /** media3 的 IO 类错误码：ERROR_CODE_IO_UNSPECIFIED(2000) .. IO_READ_POSITION_OUT_OF_RANGE(2008)。 */
    private fun isIoError(errorCode: Int): Boolean = errorCode in 2000..2008

}

/** 换源 / 点集起播时保留或指定的位置与播放态；位置在真正换源那一刻现读。 */
internal data class SwitchState(val positionMs: Long, val playWhenReady: Boolean)

/**
 * 追踪用户显式点击选集的一次性起播意图（CR-01 / CR-01-A / CR-01-B）。
 *
 * - `episodeId == null` 一律不消费（CR-01-A），避免无 ID 源刷新误消费目标集意图；
 * - 仅在真正进入起播路径（直接在线、`deferredOnlineStart` lambda、或本地命中 apply 前）消费一次；
 * - 取源失败 / 空列表终止时清理，避免后续刷新误起播（CR-01-B）。
 */
internal class EpisodeClickAutoPlayTracker {
    private var pendingEpisodeId: UUID? = null

    fun markUserEpisodeClick(episodeId: UUID?) {
        pendingEpisodeId = episodeId
    }

    fun consumeForEpisode(episodeId: UUID?): Boolean {
        val pending = pendingEpisodeId ?: return false
        if (episodeId == null || pending != episodeId) return false
        pendingEpisodeId = null
        return true
    }

    fun clearForEpisode(episodeId: UUID?) {
        if (episodeId != null && pendingEpisodeId == episodeId) {
            pendingEpisodeId = null
        }
    }

    fun clear() {
        pendingEpisodeId = null
    }
}

internal sealed interface OnlineVideoFileAction {
    data object DeferUntilLocalProbeFinishes : OnlineVideoFileAction
    data class StartNow(val switchState: SwitchState?) : OnlineVideoFileAction
}

/**
 * `videoFileLiveData` 到达时的纯决策：
 * 当 `localProbePending == true` 时绝不提前消费点击意图，留给 `deferredOnlineStart` 或 `tryPlayLocal`
 * 实际生效的那一条链路消费（CR-01-A）。
 */
internal fun resolveOnlineVideoFileAction(
    tracker: EpisodeClickAutoPlayTracker,
    episodeId: UUID?,
    localProbePending: Boolean,
): OnlineVideoFileAction {
    if (localProbePending) {
        return OnlineVideoFileAction.DeferUntilLocalProbeFinishes
    }
    return OnlineVideoFileAction.StartNow(
        consumeEpisodeClickSwitchState(tracker = tracker, episodeId = episodeId)
    )
}

/**
 * 真正进入起播路径（`deferredOnlineStart`、`tryPlayLocal` 命中或直接在线）时消费一次点击意图，
 * 生成从 0 自动起播的 [SwitchState]（CR-01-A）。
 */
internal fun consumeEpisodeClickSwitchState(
    tracker: EpisodeClickAutoPlayTracker,
    episodeId: UUID?,
): SwitchState? = if (tracker.consumeForEpisode(episodeId)) {
    SwitchState(positionMs = 0L, playWhenReady = true)
} else {
    null
}

/**
 * `fetchVideoFiles` 到达空列表或错误终止分支时清理点击意图（CR-01-B）。
 * 若本地探测仍挂起或当前已是本地播放，则保留给本地链路消费。
 */
internal fun onVideoFilesFetchTerminated(
    tracker: EpisodeClickAutoPlayTracker,
    episodeId: UUID?,
    localProbePending: Boolean,
    isLocalPlayback: Boolean,
) {
    if (!localProbePending && !isLocalPlayback) {
        tracker.clearForEpisode(episodeId)
    }
}

/** 若在线取源已提前终止（无 `deferredOnlineStart`）且本地探测也未命中，清理该集点击意图（CR-01-B）。 */
internal fun onLocalProbeMissedWithoutDeferred(
    tracker: EpisodeClickAutoPlayTracker,
    episodeId: UUID?,
    terminalFetchEpisodeId: UUID?,
) {
    if (episodeId != null && terminalFetchEpisodeId == episodeId) {
        tracker.clearForEpisode(episodeId)
    }
}

/**
 * `applyPlaybackUriInternal` 的纯决策输出（CR-01 / CR-01-C）：
 * 生产路径无论 `switch` 是否为空均通过 [resolvePlaybackUriApplyAction] 计算，
 * 当 `switch == null` 时 `targetPlayWhenReady` 恒为 `null`（保持现有播放/暂停态）。
 */
internal data class PlaybackUriApplyAction(
    val shouldPrepare: Boolean,
    val seekPositionMs: Long?,
    val targetPlayWhenReady: Boolean?,
)

internal fun resolvePlaybackUriApplyAction(
    sameUri: Boolean,
    isIdle: Boolean,
    switchPositionMs: Long?,
    switchPlayWhenReady: Boolean?,
): PlaybackUriApplyAction = if (sameUri) {
    if (switchPlayWhenReady == null) {
        PlaybackUriApplyAction(
            shouldPrepare = false,
            seekPositionMs = null,
            targetPlayWhenReady = null,
        )
    } else {
        PlaybackUriApplyAction(
            shouldPrepare = isIdle,
            seekPositionMs = switchPositionMs?.takeIf { it > 0L },
            targetPlayWhenReady = switchPlayWhenReady,
        )
    }
} else {
    PlaybackUriApplyAction(
        shouldPrepare = true,
        seekPositionMs = switchPositionMs,
        targetPlayWhenReady = switchPlayWhenReady,
    )
}

/**
 * 将按 `episodeNo` 升序排列的选集列表反转为方案 B 倒序（最新集在最上），
 * 并同步投影为 [PlayerEpisode] 列表，确保排序与封面集号同源。
 */
internal fun <T> applyDescendingPlaylistOrder(
    sortedAscendingList: MutableList<T>,
    project: (index: Int, total: Int, item: T) -> PlayerEpisode,
): List<PlayerEpisode> {
    sortedAscendingList.reverse()
    val total = sortedAscendingList.size
    return sortedAscendingList.mapIndexed { index, item -> project(index, total, item) }
}

/**
 * 按方案 B（TC-117）构建 [PlayerEpisode]：封面集号优先使用真实 `episodeNo`（兼容跨季第 13 话起号与缺集），
 * 仅当 `episodeNo` 缺失时回退为 `total - index`。
 */
internal fun createPlayerEpisode(
    index: Int,
    total: Int,
    mediaId: String,
    title: String?,
    subtitle: String?,
    thumbnailUrl: String?,
    episodeNo: Int?,
): PlayerEpisode = PlayerEpisode(
    index = index,
    mediaId = mediaId,
    title = title,
    subtitle = subtitle,
    thumbnailUrl = thumbnailUrl,
    displayNumber = episodeNo ?: (total - index),
    episodeNo = episodeNo,
)

/**
 * 计算方案 B 倒序列表在 [Player.STATE_ENDED] 时的下一集索引：
 * 第 1 话位于 `episodeCount - 1`，最新集位于 `0`；按播出顺序前进一集对应 `currentPosition - 1`，
 * 最新集播完、单集或索引越界时返回 `null` 停止。
 */
internal fun resolveNextAutoPlayPosition(
    currentPosition: Int,
    episodeCount: Int,
): Int? {
    if (episodeCount <= 1) return null
    if (currentPosition !in 1 until episodeCount) return null
    return currentPosition - 1
}

/**
 * Pure decision for how `VideoPlayerActivity.onNewIntent` handles an incoming Intent.
 *
 * 决定 `singleTask` 播放页收到新 Intent 时应忽略（含悬浮小窗恢复）、原地切集还是重建会话。
 */
internal sealed interface PlayerNewIntentAction {
    data object Ignore : PlayerNewIntentAction
    data class SwitchEpisodeInPlace(val index: Int) : PlayerNewIntentAction
    data object RecreateWithNewIntent : PlayerNewIntentAction
}

internal fun resolvePlayerNewIntentAction(
    isRestoreFromFloating: Boolean,
    currentBangumiId: String?,
    currentEpisodeId: String?,
    incomingBangumiId: String?,
    incomingEpisodeId: String?,
    matchedEpisodeIndex: Int?,
): PlayerNewIntentAction {
    if (isRestoreFromFloating) return PlayerNewIntentAction.Ignore
    if (!PlaybackSessionSnapshot.isValidUuid(incomingBangumiId) ||
        !PlaybackSessionSnapshot.isValidUuid(incomingEpisodeId)
    ) {
        return PlayerNewIntentAction.Ignore
    }
    val sameBangumi = incomingBangumiId.equals(currentBangumiId, ignoreCase = true)
    val sameEpisode = incomingEpisodeId.equals(currentEpisodeId, ignoreCase = true)
    if (sameBangumi && sameEpisode) {
        return PlayerNewIntentAction.Ignore
    }
    if (sameBangumi && matchedEpisodeIndex != null && matchedEpisodeIndex >= 0) {
        return PlayerNewIntentAction.SwitchEpisodeInPlace(matchedEpisodeIndex)
    }
    return PlayerNewIntentAction.RecreateWithNewIntent
}

/**
 * Pure decision helper for whether a double-tap play/pause toggle emits a feedback badge.
 *
 * Returns `true` for play icon, `false` for pause icon, or `null` when no effective toggle occurs.
 */
internal fun resolvePlayStateDoubleTapOutcome(
    hasController: Boolean,
    isConnected: Boolean,
    playbackState: Int,
    itemCount: Int,
    hasError: Boolean,
    playWhenReady: Boolean,
    isPlaying: Boolean,
    replaySucceeded: Boolean = true,
): Boolean? {
    if (!hasController || !isConnected || playbackState == Player.STATE_IDLE || itemCount == 0 || hasError) {
        return null
    }
    if (playbackState == Player.STATE_ENDED) {
        return if (replaySucceeded) true else null
    }
    return !(playWhenReady || isPlaying)
}
