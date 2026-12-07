package me.sunzheng.mana.ui.image

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.widget.ImageView
import coil3.dispose
import coil3.load
import coil3.request.crossfade
import coil3.request.placeholder

/**
 * 旧 View 体系页面的图片加载入口（MANA-20）。
 *
 * 与 Compose 侧的 [ManaImageLoader] 共用同一个 `ImageLoader`，因此 ImageKit 的 `tr=w-..,h-..`
 * 改写、OkHttp 会话与内存/磁盘缓存都保持一致；`placeholderColor` 语义沿用迁移前
 * 迁移前 `placeholder(ColorDrawable(dominantColor))` 的行为（非法颜色回退黑色）。
 *
 * 传入空白 url 时取消该 ImageView 上尚未完成的请求并清空图片，避免复用 holder 时
 * 还显示上一条目的封面。
 */
fun ImageView.loadUrl(url: String?, placeholderColor: String? = null) {
    val data = url?.trim()?.takeIf { it.isNotEmpty() }
    if (data == null) {
        dispose()
        setImageDrawable(null)
        return
    }
    load(data, ManaImageLoader.imageLoader(context)) {
        crossfade(200)
        placeholderColor?.let { hex ->
            placeholder(ColorDrawable(parseColorOrDefault(hex)))
        }
    }
}

private fun parseColorOrDefault(value: String): Int =
    try {
        Color.parseColor(value)
    } catch (_: IllegalArgumentException) {
        Color.BLACK
    }
