package me.sunzheng.mana.download.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.R
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.ui.DownloadManagerActivity
import javax.inject.Inject

/**
 * 下载前台服务(架构设计文档 section 5.2-4 / T3).
 *
 * - `foregroundServiceType="dataSync"` + `ServiceCompat.startForeground`, 切后台不被强杀;
 * - 通知汇总"正在下载 X 个剧集(总进度 Y%)", 点击直达 [DownloadManagerActivity];
 * - Android 12+ 后台启动受限时捕获异常降级为进程内协程继续下载, 绝不崩溃;
 * - Android 15+ `dataSync` 前台服务时限由 [onTimeout] 接管: 保存断点并全部暂停, 避免悬挂.
 */
@AndroidEntryPoint
class EpisodeDownloadService : Service() {

    companion object {
        private const val TAG = "EpisodeDownloadService"
        const val NOTIFICATION_CHANNEL_ID = "episode_downloads"
        const val NOTIFICATION_ID = 0x8E01
        private const val ACTION_START = "me.sunzheng.mana.action.DOWNLOAD_START"

        fun start(context: Context) {
            val intent = Intent(context, EpisodeDownloadService::class.java)
                .setAction(ACTION_START)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                // Android 12+ 后台启动受限 / 系统资源限制: 降级为进程内继续, 不崩溃.
                Log.w(TAG, "start download service failed, degrade to in-process", e)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, EpisodeDownloadService::class.java))
            }.onFailure { e ->
                Log.w(TAG, "stop download service failed", e)
            }
        }
    }

    @Inject
    lateinit var repository: DownloadRepository

    private var tasksObserver: Observer<List<DownloadTaskEntity>>? = null
    private var tasksLiveData: androidx.lifecycle.LiveData<List<DownloadTaskEntity>>? = null
    private var foregroundStarted = false
    private var lastProgress = -2
    private var lastText: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        repository.ensureInitialized()
        val observer = Observer<List<DownloadTaskEntity>> { tasks -> onTasksChanged(tasks) }
        tasksObserver = observer
        tasksLiveData = repository.observeAllTasks()
        tasksLiveData?.observeForever(observer)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForegroundCompat(buildNotification(emptyList(), indeterminate = true))
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
        }
        return START_STICKY
    }

    /** Android 15+: `dataSync` 累计 6 小时到点, 保存断点并全部暂停. */
    override fun onTimeout(startId: Int) {
        onSystemTimeout()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        onSystemTimeout()
    }

    private fun onSystemTimeout() {
        Log.w(TAG, "foreground dataSync timeout, pause all tasks")
        repository.onServiceTimeout()
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        tasksObserver?.let { observer -> tasksLiveData?.removeObserver(observer) }
        tasksObserver = null
        tasksLiveData = null
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun onTasksChanged(tasks: List<DownloadTaskEntity>) {
        val active = tasks.filter {
            it.status == DownloadStatus.PENDING.code || it.status == DownloadStatus.DOWNLOADING.code
        }
        if (active.isEmpty()) {
            stopForegroundCompat()
            stopSelf()
            return
        }
        try {
            notifyProgress(active)
        } catch (e: Exception) {
            Log.w(TAG, "update download notification failed", e)
        }
    }

    private fun notifyProgress(active: List<DownloadTaskEntity>) {
        val indeterminate = active.any { it.totalBytes <= 0L }
        val progress = if (indeterminate) -1 else aggregatePercent(active)
        val notification = buildNotification(active, indeterminate)
        if (!foregroundStarted) {
            startForegroundCompat(notification)
            return
        }
        if (progress != lastProgress || notificationText(active) != lastText) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, notification)
            lastProgress = progress
            lastText = notificationText(active)
        }
    }

    private fun aggregatePercent(active: List<DownloadTaskEntity>): Int {
        val total = active.sumOf { it.totalBytes }
        if (total <= 0L) return 0
        val downloaded = active.sumOf { it.downloadedBytes }
        return ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
    }

    private fun notificationText(active: List<DownloadTaskEntity>): String {
        val indeterminate = active.any { it.totalBytes <= 0L }
        val percent = if (indeterminate) 0 else aggregatePercent(active)
        return getString(R.string.download_notification_summary, active.size, percent)
    }

    private fun buildNotification(
        active: List<DownloadTaskEntity>,
        indeterminate: Boolean
    ): Notification {
        val percent = if (indeterminate) 0 else aggregatePercent(active)
        val builder = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_24dp)
            .setContentTitle(getString(R.string.download_notification_title))
            .setContentText(notificationText(active))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingIntentToManager())
            .setProgress(100, percent, indeterminate)
        return builder.build()
    }

    private fun pendingIntentToManager(): PendingIntent {
        val intent = Intent(this, DownloadManagerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getActivity(this, 0, intent, flags)
    }

    private fun startForegroundCompat(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        foregroundStarted = true
    }

    private fun stopForegroundCompat() {
        if (!foregroundStarted) return
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }.onFailure { e ->
            Log.w(TAG, "stopForeground failed", e)
        }
        foregroundStarted = false
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(NOTIFICATION_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.download_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.download_notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }
}
