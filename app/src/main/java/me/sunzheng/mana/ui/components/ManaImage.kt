package me.sunzheng.mana.ui.components

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import me.sunzheng.mana.ui.image.ManaImageLoader

/**
 * 统一的图片组件。
 *
 * [width] / [height] 为**必填**参数：所有图片都必须显式给出目标尺寸，禁止把原图拉进内存
 * （见架构 13.1）。ImageKit 的 `tr=w-..,h-..` 由 `ManaImageLoader` 的拦截器按实际尺寸补上，
 * 因此同一张图在不同尺寸下会命中 ImageKit 各自的缓存。
 *
 * TC-010：图片未加载完成或 URL 为空时必须显示与最终图同尺寸的占位块，不能出现空白 / 透明
 * 空洞或破图。占位色优先用服务端下发的 [placeholderColor]（主色），缺失或非法时回退主题色。
 */
@Composable
fun ManaImage(
    url: String?,
    contentDescription: String?,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderColor: String? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val widthPx = with(density) { width.roundToPx() }
    val heightPx = with(density) { height.roundToPx() }
    val fallbackColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val placeholder = remember(placeholderColor, fallbackColor) {
        parsePlaceholderColor(placeholderColor) ?: fallbackColor
    }
    val imageUrl = url?.trim()?.takeIf { it.isNotEmpty() }
    val imageLoader = remember(context) { ManaImageLoader.imageLoader(context) }
    val request = remember(imageUrl, widthPx, heightPx, context) {
        imageUrl?.let { data ->
            ImageRequest.Builder(context)
                .data(data)
                .size(widthPx, heightPx)
                .build()
        }
    }
    Box(
        modifier = modifier
            .size(width, height)
            .background(placeholder),
    ) {
        if (request != null) {
            AsyncImage(
                model = request,
                imageLoader = imageLoader,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
            )
        }
    }
}

/** 服务端下发的 `dominantColor` / `cover_color` 是 `#RRGGBB` 字符串，非法值回退主色占位。 */
internal fun parsePlaceholderColor(value: String?): Color? {
    val raw = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return try {
        Color(AndroidColor.parseColor(raw))
    } catch (_: IllegalArgumentException) {
        null
    }
}
