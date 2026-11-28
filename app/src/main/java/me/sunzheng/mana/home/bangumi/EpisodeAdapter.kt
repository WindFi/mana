package me.sunzheng.mana.home.bangumi

import android.content.Context
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import me.sunzheng.mana.R
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeAndWatchprogress
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.loadUrl
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.ui.EpisodeDownloadButton
import me.sunzheng.mana.utils.HostUtil.makeUp
import me.sunzheng.mana.utils.LanguageSwitchUtils
import me.sunzheng.mana.utils.PreferenceManager
import java.util.UUID

/**
 * 番剧详情页剧集列表(T5).
 *
 * 除原有"点击卡片延迟 300ms 跳播放器"外, 右侧新增 [EpisodeDownloadButton]:
 * - 仅已放送剧集(`status == 2L`)显示;
 * - 下载进度更新走 [PAYLOAD_DOWNLOAD_STATE] 局部刷新, 避免整行重绑导致缩略图闪烁;
 * - 点击下载按钮只切换下载状态, 不触发卡片跳转.
 */
class EpisodeAdapter(
    var onItemClickListener: ((View, Int, Long, EpisodeEntity) -> Unit)? = null,
    var onDownloadClickListener: ((EpisodeEntity, DownloadTaskEntity?) -> Unit)? = null
) : ListAdapter<EpisodeAndWatchprogress, EpisodeAdapter.ViewHolder>(object :
    DiffUtil.ItemCallback<EpisodeAndWatchprogress>() {
    override fun areItemsTheSame(
        oldItem: EpisodeAndWatchprogress,
        newItem: EpisodeAndWatchprogress
    ): Boolean =
        oldItem.episodeEntity.id == newItem.episodeEntity.id

    override fun areContentsTheSame(
        oldItem: EpisodeAndWatchprogress,
        newItem: EpisodeAndWatchprogress
    ): Boolean =
        oldItem.hashCode() == newItem.hashCode()

    override fun getChangePayload(
        oldItem: EpisodeAndWatchprogress,
        newItem: EpisodeAndWatchprogress
    ): Any = newItem
}) {

    companion object {
        const val PAYLOAD_DOWNLOAD_STATE = "payload_download_state"

        /** 已放送(`episodes.status == 2`)才允许下载 / 跳转播放. */
        private const val EPISODE_STATUS_AIRED = 2L
    }

    var host: String? = null

    private var downloadTasks: Map<UUID, DownloadTaskEntity> = emptyMap()

    /**
     * 观察数据变化后调用: 只对状态/进度发生变化的行发局部刷新, 避免整表重绑.
     */
    fun submitDownloadTasks(tasks: Map<UUID, DownloadTaskEntity>) {
        val previous = downloadTasks
        downloadTasks = tasks
        val list = currentList
        for (index in list.indices) {
            val episodeId = list[index].episodeEntity.id
            val oldTask = previous[episodeId]
            val newTask = tasks[episodeId]
            val changed = oldTask?.status != newTask?.status ||
                oldTask?.downloadedBytes != newTask?.downloadedBytes ||
                oldTask?.totalBytes != newTask?.totalBytes
            if (changed) {
                notifyItemChanged(index, PAYLOAD_DOWNLOAD_STATE)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_bangumidetails_fragment, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        bindFull(holder, position)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.contains(PAYLOAD_DOWNLOAD_STATE)) {
            bindDownloadState(holder, getItem(position).episodeEntity)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindFull(holder: ViewHolder, position: Int) {
        getItem(position).run {
            episodeEntity.run {
                if (TextUtils.isEmpty(host)) {
                    host = holder.itemView.context.getSharedPreferences(
                        PreferenceManager.Global.STR_SP_NAME,
                        Context.MODE_PRIVATE
                    )
                        .getString(PreferenceManager.Global.STR_KEY_HOST, "")
                }
                holder.mTitleTextView.text = nameCn
                if (status == EPISODE_STATUS_AIRED) {
                    holder.itemView.setOnClickListener { v ->
                        onItemClickListener?.invoke(v, position, getItemId(position), this)
                    }
                    holder.itemView.isClickable = true
                } else {
                    holder.itemView.setOnClickListener(null)
                    holder.itemView.isClickable = false
                }
                val coverImage = thumbnailImage
                if (coverImage != null) {
                    coverImage.url = makeUp(host, coverImage.url)
                }
                var coverColor = thumbnailImage?.dominantColor ?: thumbnailColor
                holder.mImageView.loadUrl(coverImage?.url ?: "", coverColor)
                holder.mEpisodeNoTextView.text = holder.itemView.context.getString(
                    R.string.episode_template,
                    episodeNo.toString() + ""
                )
                holder.mTitleTextView.text =
                    LanguageSwitchUtils.switchLanguageToJa(holder.itemView.context, name, nameCn)
                holder.mUpdateDateTextView.text = airdate
            }

            // watchProgress
            watchProgress?.run {
                holder.mProgressBar.visibility = View.VISIBLE
                holder.mProgressBar.max = 100
                holder.mProgressBar.progress =
                    if (percentage * 100 < 1) 1 else (percentage * 100.0).toInt()
            } ?: run {
                holder.mProgressBar.visibility = View.GONE
            }
            bindDownloadState(holder, episodeEntity)
        }
    }

    private fun bindDownloadState(holder: ViewHolder, episode: EpisodeEntity) {
        val button = holder.mDownloadButton
        if (episode.status != EPISODE_STATUS_AIRED) {
            button.visibility = View.GONE
            button.setOnClickListener(null)
            return
        }
        button.visibility = View.VISIBLE
        val task = downloadTasks[episode.id]
        if (task == null) {
            button.render(DownloadStatus.NOT_STARTED, 0L, 0L)
        } else {
            button.renderTask(task.status, task.downloadedBytes, task.totalBytes)
        }
        button.setOnClickListener {
            onDownloadClickListener?.invoke(episode, downloadTasks[episode.id])
        }
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val mTitleTextView: TextView
        val mUpdateDateTextView: TextView
        val mEpisodeNoTextView: TextView
        val mImageView: ImageView
        val mProgressBar: ProgressBar
        val mDownloadButton: EpisodeDownloadButton

        init {
            mEpisodeNoTextView = view.findViewById(R.id.item_title_textview)
            mTitleTextView = view.findViewById(R.id.item_subtitle_textview)
            mUpdateDateTextView = view.findViewById(R.id.item_etc_textview)
            mImageView = view.findViewById(R.id.item_album)
            mProgressBar = view.findViewById(R.id.item_progressbar)
            mDownloadButton = view.findViewById(R.id.btn_episode_download)
        }
    }
}
