package me.sunzheng.mana.download.ui

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.VideoPlayerActivity
import me.sunzheng.mana.ui.download.DownloadManagerScreen
import me.sunzheng.mana.ui.download.DownloadPathGateway
import me.sunzheng.mana.ui.theme.ManaTheme
import me.sunzheng.mana.ui.theme.ThemeModeController
import javax.inject.Inject

/**
 * 下载管理页的 Activity 宿主（架构 4.1：下载管理不是 NavHost 路由）。
 *
 * 保留 Activity 而不是并入 `MainActivity` 的唯一原因：它同时是下载前台通知
 * `PendingIntent` 的目标，**通知契约不变**。页面内容自 T6 起由 Compose 承载；
 * 顶栏返回、并发菜单、路径 / 权限对话框与任务行都复用 T1–T4 的公共组件。
 *
 * 入口：下载前台通知、详情页顶栏、「我的」页「下载管理」行（均为 `startActivity`）。
 */
@AndroidEntryPoint
class DownloadManagerActivity : AppCompatActivity() {

    @Inject
    lateinit var downloadPathGateway: DownloadPathGateway

    @Inject
    lateinit var themeModeController: ThemeModeController

    private val viewModel by viewModels<DownloadManagerViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ManaTheme(controller = themeModeController) {
                DownloadManagerScreen(
                    viewModel = viewModel,
                    downloadPathGateway = downloadPathGateway,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onPlay = { row ->
                        startActivity(
                            VideoPlayerActivity.newInstance(
                                context = this,
                                bangumiId = row.bangumiId,
                                episodeId = row.episodeId,
                                position = 0,
                            )
                        )
                    },
                )
            }
        }
    }
}
