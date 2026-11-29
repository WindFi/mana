package me.sunzheng.mana.download.ui

import android.content.Context
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.loadUrl
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.utils.LanguageSwitchUtils
import me.sunzheng.mana.utils.PreferenceManager
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 下载管理列表(T6).
 *
 * 进度变化用 [PAYLOAD_PROGRESS] 局部刷新(只更新状态文案/大小/圆形进度按钮),
 * 避免每次进度回调都重新加载封面对 Glide 造成抖动.
 */
class DownloadTaskAdapter(
    private val onToggle: (DownloadTaskEntity) -> Unit,
    private val onDelete: (DownloadTaskEntity) -> Unit,
    private val onPlay: (DownloadTaskEntity) -> Unit
) : ListAdapter<DownloadTaskEntity, DownloadTaskAdapter.ViewHolder>(object :
    DiffUtil.ItemCallback<DownloadTaskEntity>() {
    override fun areItemsTheSame(
        oldItem: DownloadTaskEntity,
        newItem: DownloadTaskEntity
    ): Boolean = oldItem.episodeId == newItem.episodeId

    override fun areContentsTheSame(
        oldItem: DownloadTaskEntity,
        newItem: DownloadTaskEntity
    ): Boolean = oldItem == newItem

    override fun getChangePayload(
        oldItem: DownloadTaskEntity,
        newItem: DownloadTaskEntity
    ): Any? = if (oldItem.status == newItem.status &&
        (oldItem.downloadedBytes != newItem.downloadedBytes ||
            oldItem.totalBytes != newItem.totalBytes)
    ) {
        PAYLOAD_PROGRESS
    } else {
        null
    }
}) {

    companion object {
        const val PAYLOAD_PROGRESS = "payload_download_progress"
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(
            LayoutInflater.from(parent.context)
                .inflate(R.layout.item_download_task, parent, false)
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val task = getItem(position)
        bindCover(holder, task)
        bindTexts(holder, task)
        bindActions(holder, task)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.contains(PAYLOAD_PROGRESS)) {
            bindProgress(holder, getItem(position))
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindCover(holder: ViewHolder, task: DownloadTaskEntity) {
        // 每次 bind 都读一次(SharedPreferences 本身有内存缓存): 用户切换服务器后
        // 封面不能继续拼旧 host.
        val host = holder.itemView.context.getSharedPreferences(
            PreferenceManager.Global.STR_SP_NAME,
            Context.MODE_PRIVATE
        ).getString(PreferenceManager.Global.STR_KEY_HOST, "").orEmpty()
        holder.cover.loadUrl(resolveCoverUrl(task.coverUrl, host) ?: "")
    }

    private fun bindTexts(holder: ViewHolder, task: DownloadTaskEntity) {
        val context = holder.itemView.context
        holder.bangumiName.text = LanguageSwitchUtils.switchLanguageToJa(
            context,
            task.bangumiName,
            task.bangumiNameCn
        ) ?: task.bangumiNameCn ?: task.bangumiName ?: ""
        val episodeTitle = LanguageSwitchUtils.switchLanguageToJa(
            context,
            task.episodeName,
            task.episodeNameCn
        ) ?: task.episodeNameCn ?: task.episodeName ?: ""
        val episodeNo = context.getString(R.string.episode_template, task.episodeNo.toString())
        holder.episode.text = if (episodeTitle.isBlank()) episodeNo else "$episodeNo $episodeTitle"
        bindProgress(holder, task)
    }

    private fun bindProgress(holder: ViewHolder, task: DownloadTaskEntity) {
        val context = holder.itemView.context
        holder.status.text = statusText(context, task)
        holder.size.text = sizeText(context, task)
        holder.downloadButton.renderTask(
            task.status,
            task.downloadedBytes,
            task.totalBytes
        )
    }

    private fun bindActions(holder: ViewHolder, task: DownloadTaskEntity) {
        holder.downloadButton.setOnClickListener {
            if (DownloadStatus.fromCode(task.status) == DownloadStatus.COMPLETED) {
                onPlay(task)
            } else {
                onToggle(task)
            }
        }
        holder.deleteButton.setOnClickListener { onDelete(task) }
        holder.itemView.setOnClickListener {
            if (DownloadStatus.fromCode(task.status) == DownloadStatus.COMPLETED) {
                onPlay(task)
            }
        }
    }

    private fun statusText(context: Context, task: DownloadTaskEntity): String =
        when (DownloadStatus.fromCode(task.status)) {
            DownloadStatus.NOT_STARTED -> context.getString(R.string.download_status_not_started)
            DownloadStatus.PENDING -> context.getString(R.string.download_status_pending)
            DownloadStatus.DOWNLOADING -> context.getString(
                R.string.download_status_downloading,
                percentOf(task)
            )

            DownloadStatus.PAUSED -> context.getString(R.string.download_status_paused)
            DownloadStatus.COMPLETED -> context.getString(R.string.download_status_completed)
            DownloadStatus.FAILED ->
                task.errorMessage?.takeIf { it.isNotBlank() }?.let {
                    context.getString(R.string.download_status_failed_reason, it)
                } ?: context.getString(R.string.download_status_failed)
        }

    private fun sizeText(context: Context, task: DownloadTaskEntity): String {
        val downloaded = Formatter.formatShortFileSize(context, task.downloadedBytes)
        if (task.totalBytes <= 0L) {
            return context.getString(R.string.download_size_downloaded, downloaded)
        }
        val total = Formatter.formatShortFileSize(context, task.totalBytes)
        return context.getString(R.string.download_size_format, downloaded, total)
    }

    private fun percentOf(task: DownloadTaskEntity): Int {
        if (task.totalBytes <= 0L) return 0
        return ((task.downloadedBytes.coerceAtLeast(0L) * 100L) / task.totalBytes)
            .toInt()
            .coerceIn(0, 100)
    }

    private fun resolveCoverUrl(rawUrl: String?, host: String): String? {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) return null
        if (url.toHttpUrlOrNull() != null) return url
        val base = host.trim()
        if (base.isEmpty()) return null
        return base.trimEnd('/') + "/" + url.trimStart('/')
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val cover: ImageView = view.findViewById(R.id.img_cover)
        val bangumiName: TextView = view.findViewById(R.id.text_bangumi)
        val episode: TextView = view.findViewById(R.id.text_episode)
        val status: TextView = view.findViewById(R.id.text_status)
        val size: TextView = view.findViewById(R.id.text_size)
        val downloadButton: EpisodeDownloadButton = view.findViewById(R.id.btn_download)
        val deleteButton: ImageButton = view.findViewById(R.id.btn_delete)
    }
}
