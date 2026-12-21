package me.sunzheng.mana.appfunction.domain

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import me.sunzheng.mana.account.auth.SessionLogout
import me.sunzheng.mana.account.auth.SessionOrigin
import me.sunzheng.mana.appfunction.di.AppFunctionIoDispatcher
import me.sunzheng.mana.utils.PreferenceManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Verified Mana session snapshot for executing an AppFunction call.
 *
 * 经过门禁校验的当前有效会话快照；严禁写入对外返回体或错误消息。
 */
data class AppFunctionSession(
    val host: String,
    val origin: String,
    val userName: String,
)

/**
 * Session and server host gate enforced across all 7 AppFunction entry points (OQ-3 = 3A).
 *
 * 全部 7 个 AppFunction 入口（含纯本地离线下载查询）统一执行的会话与 Host 门禁。
 */
interface AppFunctionSessionGate {
    suspend fun requireValidSession(): AppFunctionSession
}

@Singleton
internal class DefaultAppFunctionSessionGate internal constructor(
    private val hostProvider: () -> String,
    private val userNameProvider: () -> String,
    private val verifySession: (origin: String) -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
) : AppFunctionSessionGate {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        sessionLogout: SessionLogout,
        @AppFunctionIoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        hostProvider = {
            context.prefs().getString(PreferenceManager.Global.STR_KEY_HOST, "").orEmpty()
        },
        userNameProvider = {
            context.prefs().getString(PreferenceManager.Global.STR_USERNAME, "").orEmpty()
        },
        verifySession = { origin -> sessionLogout.verifyOnStartup(origin) },
        ioDispatcher = ioDispatcher,
    )

    override suspend fun requireValidSession(): AppFunctionSession = withContext(ioDispatcher) {
        val host = hostProvider().trim()
        if (host.isEmpty()) {
            throw AppFunctionPolicies.permissionRequired(
                "Server host is not configured. Please open Mana, configure your server, and sign in. / " +
                    "尚未配置服务器地址，请先打开 Mana 配置服务器并登录。"
            )
        }
        val origin = SessionOrigin.keyOfHost(host)
            ?: throw AppFunctionPolicies.permissionRequired(
                "Configured server host is invalid. Please open Mana and verify your server settings. / " +
                    "当前服务器地址配置无效，请打开 Mana 重新设置。"
            )
        if (!verifySession(origin)) {
            throw AppFunctionPolicies.permissionRequired(
                "No valid login session found. Please open Mana and sign in first. / " +
                    "当前没有有效的登录会话，请先打开 Mana 登录。"
            )
        }
        val userName = userNameProvider().trim()
        if (userName.isEmpty()) {
            throw AppFunctionPolicies.permissionRequired(
                "User account information is incomplete. Please open Mana and sign in again. / " +
                    "当前账号信息不完整，请打开 Mana 重新登录。"
            )
        }
        AppFunctionSession(
            host = host,
            origin = origin,
            userName = userName,
        )
    }

    private companion object {
        fun Context.prefs(): SharedPreferences =
            getSharedPreferences(PreferenceManager.Global.STR_SP_NAME, Context.MODE_PRIVATE)
    }
}
