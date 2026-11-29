package me.sunzheng.mana.videoplayer

import android.content.Context
import android.support.v4.media.MediaDescriptionCompat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import coil3.asDrawable
import coil3.request.ImageRequest
import me.sunzheng.mana.R
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.ui.image.ManaImageLoader
import java.util.Collections

abstract class SortListAdapter<T>(val list: MutableList<T> = mutableListOf()) : BaseAdapter() {
    override fun getCount(): Int = list.size
    override fun getItem(position: Int): T? = list[position]

    override fun getItemId(position: Int): Long = 0

    fun addAll(items: Collection<T>) {
        internalAddAll(items).run {
            list.clear()
            list.addAll(this)
        }

        internalSort()

        notifyDataSetChanged()
    }

    private fun internalAddAll(items: Collection<T>): List<T> {
        val copy = MutableList(size = list.size) { list[it] }
        Collections.copy(copy, list)
        items.forEach { source ->
            // 只有列表中不存在同一条目时才追加：
            // 原条件 `list.filter { !sameTo(source, it) }.isEmpty()` 表示“列表中所有条目都与 source 相同”，
            // 结果是重复项被反复追加（同一集显示多条），而真正的新条目永远不会被加入。
            if (list.none { sameTo(source, it) }) {
                copy.add(source)
            }
        }
        return copy
    }

    private fun internalSort() {
        for (i in 0 until list.size - 1) {
            for (j in i + 1 until list.size) {
                if (compareTo(list[i], list[j]) > 0) {
                    val value = list[i]
                    list[i] = list[j]
                    list[j] = value
                }
            }
        }
    }

    abstract fun sameTo(old: T, new: T): Boolean
    abstract fun compareTo(old: T, new: T): Int
}

class MediaDescriptionAdapter2(
    val context: Context,
    mList: List<MediaDescriptionCompat>
) : SortListAdapter<MediaDescriptionCompat>(mList.toMutableList()) {
    override fun sameTo(old: MediaDescriptionCompat, new: MediaDescriptionCompat): Boolean =
        old.mediaId == new.mediaId

    override fun compareTo(old: MediaDescriptionCompat, new: MediaDescriptionCompat): Int {
        val oldSort = old.extras?.getParcelable<EpisodeEntity>("raw")
        val newSort = new.extras?.getParcelable<EpisodeEntity>("raw")
        if (oldSort == null)
            return -1
        if (newSort == null)
            return 1
        return oldSort.episodeNo - newSort.episodeNo
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val v = convertView ?: LayoutInflater.from(context).inflate(
            R.layout.item_video_list, null
        )
        val viewHolder = v.tag ?: ViewHolder(v)
        v.tag = viewHolder
        val item = list.get(position)
        item.run {
            if (viewHolder is ViewHolder) {
                // 图片栈统一走 Coil（Q7）：与页面其余图片共用进程级 ImageLoader / 缓存，
                // 显式给目标尺寸，避免把原图拉进内存（架构 13.1）。
                viewHolder.imageView.alpha = 0.3f
                val request = ImageRequest.Builder(context)
                    .data(iconUri)
                    .size(SOURCE_THUMBNAIL_WIDTH_PX, SOURCE_THUMBNAIL_HEIGHT_PX)
                    .listener(
                        onSuccess = { _, result ->
                            viewHolder.imageView.setImageDrawable(
                                result.image.asDrawable(context.resources)
                            )
                            viewHolder.imageView.alpha = 1f
                        },
                        onError = { _, _ ->
                            viewHolder.imageView.alpha = 1f
                        },
                    )
                    .build()
                ManaImageLoader.imageLoader(context).enqueue(request)
                viewHolder.titleTextView.text = item.title
                viewHolder.seqTextView.text = "${count - position}"
            }
        }
        return v
    }

    companion object {
        /** 选集缩略图的目标尺寸（px），与旧的 `item_video_list` 尺寸同一量级。 */
        private const val SOURCE_THUMBNAIL_WIDTH_PX = 96
        private const val SOURCE_THUMBNAIL_HEIGHT_PX = 54
    }
}

internal class ViewHolder(rootView: View) {
    var imageView: ImageView
    var titleTextView: TextView
    var seqTextView: TextView

    init {
        imageView = rootView.findViewById(R.id.imageView)
        titleTextView = rootView.findViewById(R.id.title)
        seqTextView = rootView.findViewById(R.id.episode_seq_textview)
    }
}