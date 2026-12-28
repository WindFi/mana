package me.sunzheng.mana.ui.profile

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.sunzheng.mana.download.config.DownloadPreferences
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import kotlin.math.roundToInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.sunzheng.mana.R
import me.sunzheng.mana.ThemeMode
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.ui.DownloadManagerActivity
import me.sunzheng.mana.download.ui.DownloadPathController
import me.sunzheng.mana.ui.LocalShellTabInsets
import me.sunzheng.mana.ui.download.DownloadPathDialogHost
import me.sunzheng.mana.ui.download.DownloadPermissionUi
import me.sunzheng.mana.ui.download.rememberDownloadPathController
import me.sunzheng.mana.ui.theme.ThemeOption

/** 「我的」页仪器测试锚点（8 项设置 + 下载管理 + 登出）。 */
object ProfileTestTags {
    const val CONTENT = "mana-profile-content"

    const val AUTO_PLAY = "mana-profile-autoplay"
    const val JA_FIRST = "mana-profile-ja-first"
    const val BACKGROUND_PLAYBACK = "mana-profile-background-playback"
    const val FLOATING_WINDOW = "mana-profile-floating-window"
    const val DOWNLOAD_CONCURRENCY = "mana-profile-download-concurrency"
    const val DOWNLOAD_CONCURRENCY_SLIDER = "mana-profile-download-concurrency-slider"
    const val DOWNLOAD_PATH = "mana-profile-download-path"
    const val DOWNLOAD_MANAGER = "mana-profile-download-manager"
    const val THEME = "mana-profile-theme"
    const val CURRENT_NODE = "mana-profile-current-node"
    const val LOGOUT = "mana-profile-logout"

    /** 主题单选项（TC-004）：直接展示在设置页，点击即生效。 */
    fun themeOption(index: Int): String = "mana-profile-theme-option-$index"
}

/**
 * 「我的」页（对位 `MySettingsActivity` + `res/xml/pref_settings.xml` 全 8 项）。
 *
 * 顺序与基线一致：自动播放、优先显示日语、允许后台播放、后台小窗播放、最大同时下载数、
 * 下载保存路径、深色主题、当前节点；其后是「下载管理」行与「登出」项（架构 7.4）。
 *
 * 顶栏由 [me.sunzheng.mana.ui.MainScaffold] 统一提供，本页不自带 Toolbar。
 */
@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val downloadPathController = rememberDownloadPathController(
        gateway = viewModel.downloadGateway,
        onPathUpdated = viewModel::refreshDownloadPath,
    )

    // 悬浮窗授权：授权成功 → 打开小窗；失败 → 保持关闭并提示（文案取基线）。
    val overlayPermissionFlow = DownloadPermissionUi.rememberOverlayPermissionFlow { granted ->
        if (granted) {
            viewModel.confirmFloatingWindowEnabled()
        } else {
            viewModel.dismissOverlayPermissionRequest()
            Toast.makeText(
                context,
                R.string.floating_window_permission_denied,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    val notificationPermissionRequester = DownloadPermissionUi.rememberNotificationPermissionRequester()

    // 回到前台重读设置：节点可能在播放页变更、并发数可能在下载管理页变更、悬浮窗权限可能被撤销。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refresh()
    }

    var showLogoutDialog by rememberSaveable { mutableStateOf(false) }

    DownloadPathDialogHost(controller = downloadPathController)

    ProfileContent(
        state = state,
        onAutoPlayChange = viewModel::setAutoPlay,
        onJaFirstChange = viewModel::setJaFirst,
        onBackgroundPlaybackChange = viewModel::setBackgroundPlayback,
        onFloatingWindowChange = viewModel::requestFloatingWindowToggle,
        onConcurrencyChange = viewModel::setDownloadConcurrency,
        onPathClick = {
            when (val health = state.storageHealth) {
                is StorageHealth.Invalid -> downloadPathController.showRecoveryDialog(health)
                else -> downloadPathController.showPathConfigDialog()
            }
        },
        onDownloadManagerClick = {
            // 通知权限与旧下载管理页同权限同语义，只是把引导提前到入口点击时。
            notificationPermissionRequester()
            context.startActivity(Intent(context, DownloadManagerActivity::class.java))
        },
        onThemeModeChange = viewModel::setThemeMode,
        onLogoutClick = { showLogoutDialog = true },
    )

    if (showLogoutDialog) {
        ProfileLogoutDialog(
            onConfirm = {
                showLogoutDialog = false
                viewModel.logout()
            },
            onDismiss = { showLogoutDialog = false },
        )
    }

    if (state.pendingOverlayPermission) {
        DownloadPermissionUi.OverlayPermissionDialog(
            onGoToSettings = {
                // 先收起引导，等待系统设置返回后的复检结果。
                viewModel.dismissOverlayPermissionRequest()
                overlayPermissionFlow.request()
            },
            onDismiss = viewModel::dismissOverlayPermissionRequest,
        )
    }
}

/**
 * 纯展示的「我的」页内容：不持有 ViewModel，可被仪器测试直接组合（无需 Hilt）。
 */
@Composable
internal fun ProfileContent(
    state: ProfileUiState,
    onAutoPlayChange: (Boolean) -> Unit = {},
    onJaFirstChange: (Boolean) -> Unit = {},
    onBackgroundPlaybackChange: (Boolean) -> Unit = {},
    onFloatingWindowChange: (Boolean) -> Unit = {},
    onConcurrencyChange: (Int) -> Unit = {},
    onPathClick: () -> Unit = {},
    onDownloadManagerClick: () -> Unit = {},
    onThemeModeChange: (ThemeMode) -> Unit = {},
    onLogoutClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val tabInsets = LocalShellTabInsets.current
    val pathSummary = state.storageHealth
        ?.let { health -> DownloadPathController.formatSettingsSummary(context, health) }
        ?: stringResource(R.string.compose_profile_download_path_summary_loading)
    // 名称只存资源 id，在 Compose 里解析：应用语言切换不重建 Activity，缓存字符串会停在旧语言。
    val themeSummary = state.themeOptions.firstOrNull { it.mode == state.themeMode }
        ?.let { stringResource(it.labelRes) }
        ?: stringResource(R.string.title_theme)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = tabInsets.shownBottomBarExtraDp())
            .testTag(ProfileTestTags.CONTENT),
    ) {
        SwitchRow(
            tag = ProfileTestTags.AUTO_PLAY,
            title = stringResource(R.string.pref_title_autoplay),
            summary = stringResource(R.string.pref_description_auto_play),
            checked = state.autoPlay,
            onCheckedChange = onAutoPlayChange,
        )
        SwitchRow(
            tag = ProfileTestTags.JA_FIRST,
            title = stringResource(R.string.pref_title_ja_first),
            summary = stringResource(R.string.pref_description_ja_first_display),
            checked = state.jaFirst,
            onCheckedChange = onJaFirstChange,
        )
        SwitchRow(
            tag = ProfileTestTags.BACKGROUND_PLAYBACK,
            title = stringResource(R.string.pref_title_background_playback),
            summary = stringResource(R.string.pref_description_background_playback),
            checked = state.backgroundPlayback,
            onCheckedChange = onBackgroundPlaybackChange,
        )
        SwitchRow(
            tag = ProfileTestTags.FLOATING_WINDOW,
            title = stringResource(R.string.pref_title_floating_window),
            summary = stringResource(R.string.pref_description_floating_window),
            checked = state.floatingWindow,
            // 依赖禁用：后台播放关闭时整行不可操作（基线 `android:dependency`）。
            enabled = state.floatingWindowEnabled,
            onCheckedChange = onFloatingWindowChange,
        )
        ConcurrencySliderRow(
            tag = ProfileTestTags.DOWNLOAD_CONCURRENCY,
            title = stringResource(R.string.pref_title_download_concurrency),
            value = state.downloadConcurrency,
            onChange = onConcurrencyChange,
        )
        ActionRow(
            tag = ProfileTestTags.DOWNLOAD_PATH,
            title = stringResource(R.string.pref_title_download_path),
            summary = pathSummary,
            onClick = onPathClick,
        )
        ActionRow(
            tag = ProfileTestTags.DOWNLOAD_MANAGER,
            title = stringResource(R.string.title_download_manager),
            summary = stringResource(R.string.compose_profile_download_manager_summary),
            onClick = onDownloadManagerClick,
        )
        ThemeSection(
            options = state.themeOptions,
            selectedMode = state.themeMode,
            summary = themeSummary,
            onSelect = onThemeModeChange,
        )
        ReadOnlyRow(
            tag = ProfileTestTags.CURRENT_NODE,
            title = stringResource(R.string.pref_title_current_node),
            summary = state.currentNodeSummary,
        )
        HorizontalDivider()
        ActionRow(
            tag = ProfileTestTags.LOGOUT,
            title = stringResource(R.string.title_logout),
            summary = null,
            onClick = onLogoutClick,
        )
    }
}

/**
 * 深浅模式横向选择按钮（TC-004 v1.4）：直接内联在设置页，点选即生效，不弹 dialog / 遮罩。
 *
 * 选项来自 `ThemeModeController.options`（API 24–28 两项、API 29+ 三项），本组件只按顺序渲染，
 * 不硬编码第三项；选中项摘要同步显示在标题行。
 */
@Composable
private fun ThemeSection(
    options: List<ThemeOption>,
    selectedMode: ThemeMode,
    summary: String,
    onSelect: (ThemeMode) -> Unit,
) {
    Column(modifier = Modifier.testTag(ProfileTestTags.THEME)) {
        ListItem(
            headlineContent = { Text(text = stringResource(R.string.title_theme)) },
            supportingContent = {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        )
        // TC-004 v1.4：横向选择按钮，点选即生效；选项数仍随 API 由 controller 过滤。
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        ) {
            options.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = option.mode == selectedMode,
                    onClick = { onSelect(option.mode) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    modifier = Modifier.testTag(ProfileTestTags.themeOption(index)),
                    label = {
                        Text(
                            text = stringResource(option.labelRes),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
    }
}

/**
 * Returns true when a slider movement crosses onto a different discrete concurrency step.
 */
internal fun shouldTriggerConcurrencyHaptic(previousValue: Float, nextValue: Float): Boolean =
    nextValue.roundToInt() != previousValue.roundToInt()

/**
 * 最大同时下载数滑块: 范围沿用下载模块的 [DownloadPreferences.MIN_CONCURRENCY]..[MAX_CONCURRENCY].
 * 拖动时只更新本地显示, 跨档位时触发触觉反馈, 松手后写回; 避免每一帧都触发 SharedPreferences 写入.
 */
@Composable
private fun ConcurrencySliderRow(
    tag: String,
    title: String,
    value: Int,
    onChange: (Int) -> Unit,
) {
    val hapticFeedback = LocalHapticFeedback.current
    var sliderValue by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(modifier = Modifier.testTag(tag)) {
        ListItem(
            headlineContent = { Text(text = title) },
            supportingContent = {
                Text(
                    text = stringResource(
                        R.string.download_concurrency_summary,
                        sliderValue.roundToInt(),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
        )
        Slider(
            value = sliderValue,
            onValueChange = { nextValue ->
                if (shouldTriggerConcurrencyHaptic(sliderValue, nextValue)) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.SegmentTick)
                }
                sliderValue = nextValue
            },
            onValueChangeFinished = { onChange(sliderValue.roundToInt()) },
            valueRange = DownloadPreferences.MIN_CONCURRENCY.toFloat()..
                DownloadPreferences.MAX_CONCURRENCY.toFloat(),
            steps = DownloadPreferences.MAX_CONCURRENCY - DownloadPreferences.MIN_CONCURRENCY - 1,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag(ProfileTestTags.DOWNLOAD_CONCURRENCY_SLIDER),
        )
    }
}

@Composable
private fun SwitchRow(
    tag: String,
    title: String,
    summary: String?,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clickable(enabled = enabled) { onCheckedChange(!checked) },
        headlineContent = { Text(text = title) },
        supportingContent = summary?.let {
            {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        },
    )
}

@Composable
private fun ActionRow(
    tag: String,
    title: String,
    summary: String?,
    onClick: () -> Unit,
) {
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clickable(onClick = onClick),
        headlineContent = { Text(text = title) },
        supportingContent = summary?.let {
            {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    )
}

@Composable
private fun ReadOnlyRow(
    tag: String,
    title: String,
    summary: String,
) {
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
        headlineContent = { Text(text = title) },
        supportingContent = {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}
