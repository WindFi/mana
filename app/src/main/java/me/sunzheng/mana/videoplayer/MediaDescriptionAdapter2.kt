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

abstract class SortListAdapter<T>(val list: MutableList<T> = mutableListOf()) : BaseAdapter() {
    override fun getCount(): Int = list.size
    override fun getItem(position: Int): T? = list[position]

    override fun getItemId(position: Int): Long = 0

    fun addAll(items: Collection<T>) {
        mergeAndSortUnique(
            target = list,
            items = items,
            sameTo = ::sameTo,
            compareTo = ::compareTo,
        )
        notifyDataSetChanged()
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
        return compareEpisodeEntitiesAscending(oldSort, newSort)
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

internal fun <T> mergeAndSortUnique(
    target: MutableList<T>,
    items: Collection<T>,
    sameTo: (old: T, new: T) -> Boolean,
    compareTo: (old: T, new: T) -> Int,
) {
    items.forEach { source ->
        if (target.none { sameTo(source, it) }) {
            target.add(source)
        }
    }
    for (i in 0 until target.size - 1) {
        for (j in i + 1 until target.size) {
            if (compareTo(target[i], target[j]) > 0) {
                val value = target[i]
                target[i] = target[j]
                target[j] = value
            }
        }
    }
}

/**
 * Shared ascending comparator by [EpisodeEntity.episodeNo] (nulls first, reversed afterwards for Option B).
 */
internal fun compareEpisodeEntitiesAscending(
    oldSort: EpisodeEntity?,
    newSort: EpisodeEntity?,
): Int {
    if (oldSort == null) return -1
    if (newSort == null) return 1
    return oldSort.episodeNo.compareTo(newSort.episodeNo)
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