package me.sunzheng.mana.ui.host

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.util.PatternsCompat
import kotlin.math.roundToInt
import me.sunzheng.mana.R
import me.sunzheng.mana.ui.components.ManaBrandStatusBarScrim
import me.sunzheng.mana.ui.components.ManaBrandTopAppBar
import me.sunzheng.mana.utils.PreferenceManager

/**
 * 节点配置（对位 `HostFragment` + `fragment_hostdialog` 的旧版全屏页）。
 *
 * 登录前是独立页面：顶栏 + Host 输入 + 「开始」按钮，不是 dialog / bottom sheet（TC-119）。
 * 校验与落盘保持基线：`PatternsCompat.WEB_URL` 校验，非法时提示 `error_invalid_host` 并停留；
 * 合法则写入 `global` 私有 SP 的 `host` 键，然后由路由层返回登录页。
 */
@Composable
fun HostScreen(onConfirmed: (viaIme: Boolean) -> Unit) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val preferences = remember(context) {
        context.getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
    }
    var host by rememberSaveable {
        mutableStateOf(
            preferences.getString(PreferenceManager.Global.STR_KEY_HOST, "").orEmpty(),
        )
    }
    var error by rememberSaveable { mutableStateOf(false) }
    var hostFocused by remember { mutableStateOf(false) }
    val invalidMessage = stringResource(R.string.error_invalid_host)
    val scrollState = rememberScrollState()
    // 布局几何只用普通数组暂存（不参与重组）：[0] = 输入框顶在窗口中的 y，[1] = 高度。
    val hostGeometry = remember { IntArray(2) }
    val scrollTopInWindow = remember { IntArray(1) }

    // 键盘弹起会改变滚动视口高度；输入框 / 校验提示不在视口内时把输入框滚到视口顶部。
    // 只依赖焦点 / 视口尺寸，用户之后手动滚动不会被反复拉回。
    LaunchedEffect(hostFocused, scrollState.viewportSize) {
        if (!hostFocused || hostGeometry[1] <= 0) {
            return@LaunchedEffect
        }
        withFrameNanos { }
        val topInViewport = hostGeometry[0] - scrollTopInWindow[0]
        val viewportHeight = scrollState.viewportSize
        if (topInViewport >= 0 && topInViewport + hostGeometry[1] <= viewportHeight) {
            return@LaunchedEffect
        }
        val target = (scrollState.value + topInViewport).coerceIn(0, scrollState.maxValue)
        scrollState.animateScrollTo(target)
    }

    fun confirm(viaIme: Boolean) {
        val candidate = host.trim()
        if (candidate.isEmpty() || !PatternsCompat.WEB_URL.matcher(candidate).matches()) {
            error = true
            return
        }
        error = false
        // 从键盘 Go 进入账户页时保留焦点/键盘，由账户页首个输入框接手，
        // 保证两页切换「只换内容、FAB 不动」（TC-123）。
        if (!viaIme) {
            focusManager.clearFocus()
        }
        preferences.edit()
            .putString(PreferenceManager.Global.STR_KEY_HOST, candidate)
            .apply()
        onConfirmed(viaIme)
    }

    Scaffold(
        // 顶栏在下面的滚动区内（MANA-31），状态栏区域单独铺品牌色，收起态与首页一致。
        topBar = { ManaBrandStatusBarScrim() },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { confirm(viaIme = false) },
                // Scaffold 的 FAB 槽位已按 contentWindowInsets 让出导航栏；这里只补 IME 超出
                // 导航栏的高度，避免两者相加把 FAB 抬到键盘上方 64dp（用户验收「FAB 太高」）。
                // 三键/手势导航下都只保留 16dp 间距（TC-123）。
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.ime.exclude(WindowInsets.navigationBars),
                ),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = stringResource(R.string.title_start),
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // 与账户页一致：顶栏也放进滚动区，横屏 + 键盘时把顶栏滚出视口后，Host 输入框
                // 与校验提示仍有足够高度完整落在键盘上方；竖屏内容不足一屏不产生滚动（MANA-31）。
                .consumeWindowInsets(
                    WindowInsets.systemBars.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
                    ),
                )
                // 先把视口收缩到键盘上方再滚动；IME 留白放在 scroll 内部不会收缩视口。
                .windowInsetsPadding(
                    WindowInsets.ime.exclude(WindowInsets.navigationBars),
                )
                .onGloballyPositioned {
                    scrollTopInWindow[0] = it.positionInWindow().y.roundToInt()
                }
                .verticalScroll(scrollState),
        ) {
            // TC-119：登录前 Host 页标题为 Mana。
            ManaBrandTopAppBar(title = stringResource(R.string.app_name))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    // 校验提示在输入框下方；横屏 + 键盘时留出可滚动空间，输入框顶到视口顶部后
                    // 提示仍落在键盘上方（MANA-31）。竖屏内容不足一屏，不产生滚动。
                    .padding(bottom = 120.dp),
            ) {
                Spacer(modifier = Modifier.height(24.dp))
                OutlinedTextField(
                    value = host,
                    onValueChange = {
                        host = it
                        error = false
                    },
                    label = { Text(stringResource(R.string.hint_fragment_login_host)) },
                    singleLine = true,
                    isError = error,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Go,
                    ),
                    keyboardActions = KeyboardActions(onGo = { confirm(viaIme = true) }),
                    trailingIcon = if (host.isNotEmpty()) {
                        {
                            IconButton(onClick = { host = "" }) {
                                Icon(
                                    imageVector = Icons.Filled.Clear,
                                    contentDescription = stringResource(R.string.clear_text),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned {
                            hostGeometry[0] = it.positionInWindow().y.roundToInt()
                            hostGeometry[1] = it.size.height
                        }
                        .onFocusChanged { hostFocused = it.isFocused },
                )
                if (error) {
                    Text(
                        text = invalidMessage,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}
