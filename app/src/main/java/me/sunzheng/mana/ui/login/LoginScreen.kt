package me.sunzheng.mana.ui.login

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import me.sunzheng.mana.R
import me.sunzheng.mana.account.AccountViewModel
import me.sunzheng.mana.core.net.Resource
import me.sunzheng.mana.core.net.Status
import me.sunzheng.mana.ui.components.ManaBrandStatusBarScrim
import me.sunzheng.mana.ui.components.ManaBrandTopAppBar
import me.sunzheng.mana.utils.PreferenceManager

/**
 * 登录页（对位 `LoginFragment` + `fragment_login`）。
 *
 * 1:1 还原：用户名 / 密码、「记住并自动登录」勾选、登录按钮、节点配置入口；登录成功/失败的
 * 表现与成功后的凭据落盘（`global` SP 的 `rememberd` / `username` / `password`）与基线一致。
 * 自动登录由启动壳（[me.sunzheng.mana.LoginActivity]）的会话判定负责，本页不做二次判据。
 */
@Composable
fun LoginScreen(
    onLoggedIn: () -> Unit,
    autoFocusUsername: Boolean = false,
    onAutoFocusConsumed: () -> Unit = {},
    viewModel: AccountViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner: LifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val usernameFocusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    // 布局几何只用普通数组暂存（不参与重组）：[0] = 密码框顶在窗口中的 y，[1] = 高度。
    val passwordGeometry = remember { IntArray(2) }
    val scrollTopInWindow = remember { IntArray(1) }

    // 从 Host 的键盘 Go 进入时，由本页用户名框接手焦点/键盘，FAB 不会因 IME 收起而跳变（TC-123）。
    LaunchedEffect(autoFocusUsername) {
        if (autoFocusUsername) {
            onAutoFocusConsumed()
            usernameFocusRequester.requestFocus()
        }
    }

    val preferences = remember(context) {
        context.getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
    }

    var username by rememberSaveable { mutableStateOf("") }
    var passwordValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(""))
    }
    val password = passwordValue.text
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var passwordFocused by remember { mutableStateOf(false) }

    // 键盘弹起会改变滚动视口高度；密码框不在视口内时把它滚到视口顶部，保证完整可见。
    // 只依赖焦点 / 视口尺寸，用户之后手动滚动不会被反复拉回。
    LaunchedEffect(passwordFocused, scrollState.viewportSize) {
        if (!passwordFocused || passwordGeometry[1] <= 0) {
            return@LaunchedEffect
        }
        withFrameNanos { }
        val topInViewport = passwordGeometry[0] - scrollTopInWindow[0]
        val viewportHeight = scrollState.viewportSize
        if (topInViewport >= 0 && topInViewport + passwordGeometry[1] <= viewportHeight) {
            return@LaunchedEffect
        }
        val target = (scrollState.value + topInViewport).coerceIn(0, scrollState.maxValue)
        scrollState.animateScrollTo(target)
    }

    var remember by rememberSaveable {
        mutableStateOf(
            preferences.getBoolean(PreferenceManager.Global.BOOL_IS_REMEMBERD, false),
        )
    }
    var submitting by remember { mutableStateOf(false) }
    var pending: LiveData<Resource<String>>? by remember { mutableStateOf(null) }

    fun submit() {
        if (submitting) {
            return
        }
        keyboard?.hide()
        focusManager.clearFocus()
        submitting = true
        try {
            pending = viewModel.siginIn(username, password, remember)
        } catch (e: IllegalArgumentException) {
            submitting = false
            scope.launch { snackbarHostState.showSnackbar(e.localizedMessage.orEmpty()) }
        }
    }

    // 登录结果只观察一次：成功落盘并进入首页；失败解除观察并允许重试（不叠加请求）。
    DisposableEffect(pending) {
        val source = pending
        if (source == null) {
            onDispose { }
        } else {
            val observer = Observer<Resource<String>> { resource ->
                when (resource.code) {
                    Status.SUCCESS -> {
                        preferences.edit()
                            .putBoolean(PreferenceManager.Global.BOOL_IS_REMEMBERD, remember)
                            .putString(PreferenceManager.Global.STR_USERNAME, username)
                            .putString(PreferenceManager.Global.STR_PASSWORD, password)
                            .apply()
                        onLoggedIn()
                    }

                    Status.ERROR -> {
                        submitting = false
                        pending = null
                        scope.launch {
                            snackbarHostState.showSnackbar(resource.message.orEmpty())
                        }
                    }

                    Status.LOADING -> Unit
                }
            }
            source.observe(lifecycleOwner, observer)
            onDispose { source.removeObserver(observer) }
        }
    }

    Scaffold(
        // 顶栏在下面的滚动区内（MANA-31），状态栏区域单独铺品牌色，收起态与首页一致。
        topBar = { ManaBrandStatusBarScrim() },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { submit() },
                // 与 Host 页同一策略：只补 IME 超出导航栏的高度，避免 FAB 被抬到键盘上方 64dp。
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.ime.exclude(WindowInsets.navigationBars),
                ),
            ) {
                if (submitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                } else {
                    Icon(
                        imageVector = if (passwordFocused) {
                            Icons.AutoMirrored.Filled.Login
                        } else {
                            Icons.AutoMirrored.Filled.ArrowForward
                        },
                        contentDescription = stringResource(
                            R.string.title_fragment_login_button,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                // 顶栏随页面一起滚动：横屏 + 键盘时把顶栏滚出视口后，密码框仍有足够高度完整
                // 落在键盘上方；竖屏内容不足一屏，不产生滚动，视觉与改动前一致（MANA-31）。
                // 系统栏前一步已由 innerPadding 让出，这里只消费顶 / 横向，避免顶栏重复加状态栏，
                // 同时保留 navigationBars 供下面的 IME 差集计算。
                .consumeWindowInsets(
                    WindowInsets.systemBars.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
                    ),
                )
                // IME 留白必须在滚动之前：先让视口收缩到键盘上方，滚动与聚焦 bring-into-view
                // 才能把密码框带到键盘上方（MANA-31）。
                .windowInsetsPadding(
                    WindowInsets.ime.exclude(WindowInsets.navigationBars),
                )
                .onGloballyPositioned {
                    scrollTopInWindow[0] = it.positionInWindow().y.roundToInt()
                }
                .verticalScroll(scrollState),
        ) {
            // 账户页右上角不再放节点按钮；Host 与账户页靠返回栈切换。
            ManaBrandTopAppBar(title = stringResource(R.string.app_name))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    // 保留 FAB 的让位，作为可滚动内容的底部空间。
                    .padding(bottom = 96.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(24.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(stringResource(R.string.hint_fragment_login_username)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Next,
                    ),
                    trailingIcon = if (username.isNotEmpty()) {
                        {
                            IconButton(onClick = { username = "" }) {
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
                        .focusRequester(usernameFocusRequester),
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = passwordValue,
                    onValueChange = { passwordValue = it },
                    label = { Text(stringResource(R.string.hint_fragment_login_password)) },
                    singleLine = true,
                    visualTransformation = if (showPassword) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) {
                                    Icons.Filled.VisibilityOff
                                } else {
                                    Icons.Filled.Visibility
                                },
                                contentDescription = stringResource(
                                    if (showPassword) R.string.password_hide else R.string.password_show,
                                ),
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned {
                            passwordGeometry[0] = it.positionInWindow().y.roundToInt()
                            passwordGeometry[1] = it.size.height
                        }
                        .onFocusChanged { passwordFocused = it.isFocused },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = remember,
                        onCheckedChange = { remember = it },
                    )
                    Text(
                        text = stringResource(R.string.text_fragment_remember),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}
