package me.sunzheng.mana

import android.os.Bundle
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.databinding.DataBindingUtil
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.account.AccountViewModel
import me.sunzheng.mana.account.auth.SessionStateHolder
import me.sunzheng.mana.databinding.ActivityLoginBinding
import javax.inject.Inject

/**
 * 启动壳（T2–T5 过渡态）。
 *
 * 终态（架构 4.1 宿主终态表）：`MainActivity` 才是唯一 Compose 宿主；本 Activity 在 T2 退化为
 * **只做会话判定并转发** 的过渡壳，完成判定后 `startActivity(MainActivity)` 并 `finish()`。
 * T6 会把 LAUNCHER 移交 `MainActivity`、会话判定并入 `MainActivity` + `login` 路由，
 * 此后本 Activity 不再被任何入口调用（方案 B 下由 T7 改写后留在 `main`）。
 *
 * 本单保持既有布局与 DataBinding 不动（[ActivityLoginBinding] 只用于过渡期的启动底色），
 * 登录 / 节点配置 UI 已迁到 Compose 的 `login` / `host` 路由。
 */
@AndroidEntryPoint
class LoginActivity @Inject constructor() : AppCompatActivity() {
    val viewModel by viewModels<AccountViewModel>()

    /** 「会话被外部清掉就退出当前页面回登录页」的进程级协调器安装要用（design D16）。 */
    @Inject
    lateinit var sessionState: SessionStateHolder

    /** 只转发一次，避免会话判定的多次投递造成重复启动。 */
    private var forwarded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 安装点仍选这里：T2–T5 期间 LoginActivity 是 LAUNCHER，进程内必然创建过；
        // 这样 utils/App 不用认识 account（T6 随 LAUNCHER 一并移交 MainActivity）。
        SessionExitCoordinator.install(application, sessionState)
        WindowCompat.enableEdgeToEdge(window)
        // 过渡期保留既有布局与 DataBinding（不改 XML），只作为启动底色，真正 UI 在 MainActivity。
        DataBindingUtil.setContentView<ActivityLoginBinding>(this, R.layout.activity_login)
        viewModel.isLoginLiveData.observe(this) { isLoggedIn -> forward(isLoggedIn) }
        viewModel.checkIsLogin(this)
    }

    /**
     * 会话判定结果 ⇒ 转发到 [MainActivity]。
     *
     * `true` 直接进 `home`，`false` 进 `login` 门控路由（节点未配置时由 `ManaNavHost` 弹 `host`）。
     * 判定来源与基线完全一致（[AccountViewModel.checkIsLogin]），不新增本地判据。
     */
    private fun forward(isLoggedIn: Boolean) {
        if (forwarded || isFinishing) {
            return
        }
        forwarded = true
        startActivity(MainActivity.intentFor(this, isLoggedIn))
        finish()
    }
}
