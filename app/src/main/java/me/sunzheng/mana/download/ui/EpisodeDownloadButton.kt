package me.sunzheng.mana.download.ui

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.widget.AppCompatImageView
import com.google.android.material.progressindicator.CircularProgressIndicator
import me.sunzheng.mana.R
import me.sunzheng.mana.download.model.DownloadStatus

/**
 * 下载状态按钮(架构设计文档 section 5.2-5 / T4).
 *
 * 中心是状态矢量图标, 外沿是 [CircularProgressIndicator] 圆形进度环:
 * - `NOT_STARTED` 隐藏外环, 显示下载箭头;
 * - `PENDING` 不定进度旋转环;
 * - `DOWNLOADING` 有总长度时显示 `0~100%` 确定性外环, 否则不定环;
 * - `PAUSED` 静态保留当前百分比; `COMPLETED` / `FAILED` 隐藏外环并显示对应图标.
 *
 * 颜色一律显式使用 `@color/colorPrimary`(夜间主题未覆写 `colorPrimary` 属性,
 * 用 `?attr/colorPrimary` 会让进度环在深色下不可见).
 */
class EpisodeDownloadButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val progressRing: CircularProgressIndicator
    private val stateIcon: AppCompatImageView

    init {
        LayoutInflater.from(context).inflate(R.layout.view_episode_download_button, this, true)
        progressRing = findViewById(R.id.download_progress_ring)
        stateIcon = findViewById(R.id.download_state_icon)
        progressRing.max = 100
        render(DownloadStatus.NOT_STARTED, 0L, 0L)
    }

    /** 按当前状态与进度渲染(可在 RecyclerView 的 Payload 局部刷新里高频调用). */
    fun render(status: DownloadStatus, downloadedBytes: Long, totalBytes: Long) {
        val percent = percentOf(downloadedBytes, totalBytes)
        when (status) {
            DownloadStatus.NOT_STARTED -> {
                hideRing()
                setState(R.drawable.ic_download_24dp, R.string.download_action_download)
            }

            DownloadStatus.PENDING -> {
                showIndeterminateRing()
                setState(R.drawable.ic_pause_24dp, R.string.download_action_pause)
            }

            DownloadStatus.DOWNLOADING -> {
                if (totalBytes > 0L) showDeterminateRing(percent) else showIndeterminateRing()
                setState(R.drawable.ic_pause_24dp, R.string.download_action_pause)
            }

            DownloadStatus.PAUSED -> {
                showDeterminateRing(percent)
                setState(R.drawable.ic_download_24dp, R.string.download_action_resume)
            }

            DownloadStatus.COMPLETED -> {
                hideRing()
                setState(R.drawable.ic_download_done_24dp, R.string.download_action_play)
            }

            DownloadStatus.FAILED -> {
                hideRing()
                setState(R.drawable.ic_download_error_24dp, R.string.download_action_retry)
            }
        }
    }

    fun renderTask(statusCode: Int, downloadedBytes: Long, totalBytes: Long) =
        render(DownloadStatus.fromCode(statusCode), downloadedBytes, totalBytes)

    private fun setState(iconRes: Int, contentDescriptionRes: Int) {
        stateIcon.setImageResource(iconRes)
        contentDescription = context.getString(contentDescriptionRes)
    }

    private fun hideRing() {
        progressRing.visibility = View.GONE
    }

    private fun showIndeterminateRing() {
        if (!progressRing.isIndeterminate) {
            // Material 规范: visible + attached 时切换 indeterminate 会抛 IllegalStateException.
            progressRing.visibility = View.GONE
            progressRing.isIndeterminate = true
        }
        if (progressRing.visibility != View.VISIBLE) {
            progressRing.visibility = View.VISIBLE
        }
    }

    private fun showDeterminateRing(percent: Int) {
        if (progressRing.isIndeterminate) {
            progressRing.visibility = View.GONE
            progressRing.isIndeterminate = false
        }
        progressRing.setProgressCompat(percent.coerceIn(0, 100), true)
        if (progressRing.visibility != View.VISIBLE) {
            progressRing.visibility = View.VISIBLE
        }
    }

    private fun percentOf(downloadedBytes: Long, totalBytes: Long): Int {
        if (totalBytes <= 0L) return 0
        return ((downloadedBytes.coerceAtLeast(0L) * 100L) / totalBytes).toInt().coerceIn(0, 100)
    }
}
