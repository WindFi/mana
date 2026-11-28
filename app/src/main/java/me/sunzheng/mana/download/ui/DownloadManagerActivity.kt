package me.sunzheng.mana.download.ui

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import me.sunzheng.mana.R
import me.sunzheng.mana.VideoPlayerActivity
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.db.DownloadTaskEntity

/**
 * 独立下载管理页(架构设计文档 section 7.2 / T6).
 *
 * 入口: 首页侧滑抽屉 `nav_downloads`, 番剧详情页顶栏, 下载前台通知.
 * 能力: 全量任务状态/进度/大小, 开始/暂停/断点重试/删除, 并发数 1~5 修改,
 * 点击已完成任务直接拉起播放器.
 */
@AndroidEntryPoint
class DownloadManagerActivity : AppCompatActivity() {

    private val viewModel by viewModels<DownloadManagerViewModel>()

    private lateinit var toolbar: Toolbar
    private lateinit var adapter: DownloadTaskAdapter
    private lateinit var emptyView: android.view.View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_download_manager)

        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.title_download_manager)

        emptyView = findViewById(R.id.empty_view)
        adapter = DownloadTaskAdapter(
            onToggle = { task -> viewModel.toggle(task) },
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

        DownloadNotificationPermission.ensure(this)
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

        R.id.action_download_start_all -> {
            viewModel.resumeAll()
            true
        }

        R.id.action_download_pause_all -> {
            viewModel.pauseAll()
            true
        }

        else -> super.onOptionsItemSelected(item)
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
