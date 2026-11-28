package me.sunzheng.mana.download.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.R
import me.sunzheng.mana.VideoPlayerActivity
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.engine.DownloadRepository
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.StorageHealth
import me.sunzheng.mana.download.storage.StoragePermissionGate
import javax.inject.Inject

/**
 * 独立下载管理页(架构设计文档 section 5.1 / T5).
 *
 * 入口: 首页侧滑抽屉 `nav_downloads`, 番剧详情页顶栏, 下载前台通知.
 * 能力: 全量任务状态/进度/大小, 开始/暂停/断点重试/删除, 并发数 1~5 修改,
 * 下载保存路径设置与存储健康/低空间告警自愈, 点击已完成任务直接拉起播放器.
 */
@AndroidEntryPoint
class DownloadManagerActivity : AppCompatActivity() {

    @Inject
    lateinit var downloadRepository: DownloadRepository

    @Inject
    lateinit var storagePermissionGate: StoragePermissionGate

    private val viewModel by viewModels<DownloadManagerViewModel>()

    private lateinit var toolbar: Toolbar
    private lateinit var adapter: DownloadTaskAdapter
    private lateinit var emptyView: View
    private lateinit var storageBanner: View
    private lateinit var storageBannerDivider: View
    private lateinit var storageStatusText: TextView
    private lateinit var storageActionButton: TextView
    private lateinit var defaultStorageStatusColors: ColorStateList
    private lateinit var downloadPathController: DownloadPathController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_download_manager)

        downloadPathController = DownloadPathController(
            activity = this,
            repository = downloadRepository,
            permissionGate = storagePermissionGate,
            onPathUpdated = { viewModel.refreshStorageHealth() }
        )

        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.title_download_manager)

        storageBanner = findViewById(R.id.layout_storage_banner)
        storageBannerDivider = findViewById(R.id.divider_storage_banner)
        storageStatusText = findViewById(R.id.text_storage_status)
        storageActionButton = findViewById(R.id.btn_storage_action)
        defaultStorageStatusColors = storageStatusText.textColors

        emptyView = findViewById(R.id.empty_view)
        adapter = DownloadTaskAdapter(
            onToggle = { task -> onTaskToggleClicked(task) },
            onDelete = { task -> confirmDelete(task) },
            onPlay = { task -> playTask(task) }
        )
        findViewById<RecyclerView>(R.id.recycler_view).apply {
            layoutManager = LinearLayoutManager(this@DownloadManagerActivity)
            adapter = this@DownloadManagerActivity.adapter
        }

        viewModel.tasks.observe(this) { tasks ->
            adapter.submitList(tasks)
            emptyView.isVisible = tasks.isEmpty()
        }
        viewModel.maxConcurrency.observe(this) {
            updateConcurrencyMenuTitle(toolbar.menu)
            invalidateOptionsMenu()
        }
        viewModel.pathConfig.observe(this) {
            viewModel.refreshStorageHealth()
        }
        viewModel.storageHealth.observe(this) { health ->
            renderStorageBanner(health)
        }

        DownloadNotificationPermission.ensure(this)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshStorageAndReconcileAll()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.download_manager_menu, menu)
        updateConcurrencyMenuTitle(menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        updateConcurrencyMenuTitle(menu)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            onBackPressedDispatcher.onBackPressed()
            true
        }

        R.id.action_download_concurrency -> {
            showConcurrencyDialog()
            true
        }

        R.id.action_download_path -> {
            downloadPathController.showPathConfigDialog()
            true
        }

        R.id.action_download_start_all -> {
            downloadPathController.runWithPrecheck(viewModel.resumableTasks()) {
                viewModel.resumeAll()
            }
            true
        }

        R.id.action_download_pause_all -> {
            viewModel.pauseAll()
            true
        }

        else -> super.onOptionsItemSelected(item)
    }

    private fun onTaskToggleClicked(task: DownloadTaskEntity) {
        when (DownloadStatus.fromCode(task.status)) {
            DownloadStatus.PENDING, DownloadStatus.DOWNLOADING -> {
                viewModel.toggle(task)
            }

            DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                downloadPathController.runWithPrecheck(listOf(task)) {
                    viewModel.toggle(task)
                }
            }

            DownloadStatus.COMPLETED, DownloadStatus.NOT_STARTED -> Unit
        }
    }

    private fun renderStorageBanner(health: StorageHealth) {
        storageBanner.isVisible = true
        storageBannerDivider.isVisible = true
        when (health) {
            is StorageHealth.Invalid -> {
                val warningRes = if (DownloadPathController.isPermissionIssue(health.reason)) {
                    R.string.download_storage_bar_warning_permission
                } else {
                    R.string.download_storage_bar_warning_missing
                }
                storageStatusText.setText(warningRes)
                storageStatusText.setTextColor(ContextCompat.getColor(this, R.color.colorPrimary))
                storageActionButton.setText(R.string.download_storage_action_fix)
                storageActionButton.setOnClickListener {
                    downloadPathController.showStorageRecoveryDialog(health)
                }
            }

            is StorageHealth.Ready -> {
                val available = DownloadPathController.formatAvailableSpace(this, health.availableBytes)
                if (DownloadPathController.isLowSpace(health)) {
                    storageStatusText.text = getString(
                        R.string.download_storage_bar_warning_low_space,
                        available
                    )
                    storageStatusText.setTextColor(
                        ContextCompat.getColor(this, R.color.colorPrimary)
                    )
                    storageActionButton.setText(R.string.download_storage_action_fix)
                    storageActionButton.setOnClickListener {
                        downloadPathController.showPathConfigDialog()
                    }
                } else {
                    storageStatusText.text = if (health.isCustomSaf) {
                        getString(
                            R.string.download_storage_bar_custom,
                            DownloadPathController.resolveDisplayLabel(this, health),
                            available
                        )
                    } else {
                        getString(R.string.download_storage_bar_default, available)
                    }
                    storageStatusText.setTextColor(defaultStorageStatusColors)
                    storageActionButton.setText(R.string.download_storage_action_change)
                    storageActionButton.setOnClickListener {
                        downloadPathController.showPathConfigDialog()
                    }
                }
            }
        }
    }

    private fun updateConcurrencyMenuTitle(menu: Menu?) {
        val limit = viewModel.maxConcurrency.value ?: DownloadPreferences.DEFAULT_CONCURRENCY
        menu?.findItem(R.id.action_download_concurrency)?.title =
            getString(R.string.download_concurrency_menu_title, limit)
    }

    private fun showConcurrencyDialog() {
        val current = viewModel.maxConcurrency.value ?: DownloadPreferences.DEFAULT_CONCURRENCY
        val entries = arrayOf("1", "2", "3", "4", "5")
        val checkedItem = (current - 1).coerceIn(0, entries.lastIndex)
        AlertDialog.Builder(this)
            .setTitle(R.string.download_concurrency_title)
            .setSingleChoiceItems(entries, checkedItem) { dialog, which ->
                viewModel.setConcurrency(which + 1)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.download_cancel, null)
            .show()
    }

    private fun confirmDelete(task: DownloadTaskEntity) {
        AlertDialog.Builder(this)
            .setTitle(R.string.download_delete_title)
            .setMessage(R.string.download_delete_message)
            .setPositiveButton(R.string.download_delete_confirm) { _, _ ->
                viewModel.remove(task.episodeId)
            }
            .setNegativeButton(R.string.download_cancel, null)
            .show()
    }

    private fun playTask(task: DownloadTaskEntity) {
        startActivity(
            VideoPlayerActivity.newInstance(
                this,
                bangumiId = task.bangumiId,
                episodeId = task.episodeId,
                position = 0
            )
        )
    }
}
