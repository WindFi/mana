package me.sunzheng.mana.ui.components

import android.graphics.Color as AndroidColor
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.delay
import me.sunzheng.mana.ui.image.ManaImageLoader
import me.sunzheng.mana.ui.motion.ManaMotionSpec
import me.sunzheng.mana.ui.motion.rememberReducedMotion
import me.sunzheng.mana.ui.theme.LocalManaDarkTheme

internal object ManaImageMotionSpec {
    const val SHIMMER_DELAY_MS = 150L
    const val SHIMMER_PERIOD_MS = 1200
    const val SHIMMER_FADE_OUT_MS = 200
    const val CROSSFADE_DURATION_MS = 220
    const val SHIMMER_BAND_FRACTION = 0.45f
    const val SHIMMER_LIGHT_ALPHA = 0.22f
    const val SHIMMER_DARK_ALPHA = 0.16f
}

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
    val reducedMotion = rememberReducedMotion()
    val isDarkTheme = LocalManaDarkTheme.current
    val imageUrl = url?.trim()?.takeIf { it.isNotEmpty() }
    val imageLoader = remember(context) { ManaImageLoader.imageLoader(context) }
    val request = remember(imageUrl, widthPx, heightPx, context, reducedMotion) {
        imageUrl?.let { data ->
            ImageRequest.Builder(context)
                .data(data)
                .apply {
                    if (widthPx > 0 && heightPx > 0) {
                        size(widthPx, heightPx)
                    }
                    if (reducedMotion) {
                        crossfade(false)
                    } else {
                        crossfade(ManaImageMotionSpec.CROSSFADE_DURATION_MS)
                    }
                }
                .build()
        }
    }

    var isLoading by remember(imageUrl) { mutableStateOf(false) }
    var isFailed by remember(imageUrl) { mutableStateOf(false) }
    var shimmerActive by remember(imageUrl) { mutableStateOf(false) }

    LaunchedEffect(imageUrl, isLoading, isFailed, reducedMotion) {
        if (isLoading && !isFailed && !reducedMotion) {
            delay(ManaImageMotionSpec.SHIMMER_DELAY_MS)
            shimmerActive = true
        } else {
            shimmerActive = false
        }
    }

    val shimmerAlpha by animateFloatAsState(
        targetValue = if (shimmerActive) 1f else 0f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            tween(
                durationMillis = ManaImageMotionSpec.SHIMMER_FADE_OUT_MS,
                easing = ManaMotionSpec.StandardEasing,
            )
        },
        label = "manaImageShimmerAlpha",
    )

    Box(
        modifier = modifier
            .size(width, height)
            .clipToBounds()
            .background(placeholder),
    ) {
        if (shimmerAlpha > 0f && !reducedMotion && !isFailed && widthPx > 0 && heightPx > 0) {
            ManaImageShimmer(
                alpha = shimmerAlpha,
                peakAlpha = if (isDarkTheme) {
                    ManaImageMotionSpec.SHIMMER_DARK_ALPHA
                } else {
                    ManaImageMotionSpec.SHIMMER_LIGHT_ALPHA
                },
            )
        }
        if (request != null) {
            AsyncImage(
                model = request,
                imageLoader = imageLoader,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                onState = { state ->
                    when (state) {
                        is AsyncImagePainter.State.Loading -> {
                            isLoading = true
                            isFailed = false
                        }
                        is AsyncImagePainter.State.Success -> {
                            isLoading = false
                            isFailed = false
                        }
                        is AsyncImagePainter.State.Error -> {
                            isLoading = false
                            isFailed = true
                        }
                        AsyncImagePainter.State.Empty -> {
                            isLoading = false
                            isFailed = false
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun ManaImageShimmer(
    alpha: Float,
    peakAlpha: Float,
) {
    val transition = rememberInfiniteTransition(label = "manaImageShimmer")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = ManaImageMotionSpec.SHIMMER_PERIOD_MS,
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "manaImageShimmerProgress",
    )
    Canvas(modifier = Modifier.fillMaxSize()) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val bandWidth = size.width * ManaImageMotionSpec.SHIMMER_BAND_FRACTION
        val startX = -bandWidth + (size.width + bandWidth * 2f) * progress
        val endX = startX + bandWidth
        val highlight = Color.White.copy(alpha = (peakAlpha * alpha).coerceIn(0f, 1f))
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(Color.Transparent, highlight, Color.Transparent),
                start = Offset(x = startX, y = 0f),
                end = Offset(x = endX, y = 0f),
            ),
        )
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
