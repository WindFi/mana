package me.sunzheng.mana.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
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
 */
@Composable
fun ManaImage(
    url: String?,
    contentDescription: String?,
    width: Dp,
    height: Dp,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val widthPx = with(density) { width.roundToPx() }
    val heightPx = with(density) { height.roundToPx() }
    val imageLoader = remember(context) { ManaImageLoader.imageLoader(context) }
    val request = remember(url, widthPx, heightPx) {
        ImageRequest.Builder(context)
            .data(url)
            .size(widthPx, heightPx)
            .build()
    }
    AsyncImage(
        model = request,
        imageLoader = imageLoader,
        contentDescription = contentDescription,
        modifier = modifier.size(width, height),
        contentScale = contentScale,
    )
}
