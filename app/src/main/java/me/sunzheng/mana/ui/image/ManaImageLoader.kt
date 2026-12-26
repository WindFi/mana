package me.sunzheng.mana.ui.image

import android.content.Context
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.intercept.Interceptor
import coil3.network.CacheStrategy
import coil3.network.ConnectivityChecker
import coil3.network.NetworkFetcher
import coil3.network.okhttp.asNetworkClient
import coil3.request.ImageResult
import coil3.size.Dimension
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import me.sunzheng.mana.utils.HostUtil
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把 ImageKit 图片改写为「显式目标尺寸」后的 url。
 *
 * 语义严格沿用 [HostUtil.imagekitSupport]：仅 `https://ik.imagekit.io` 生效、尺寸向上取整到 20 的倍数、
 * 已有 `tr` 参数时保持原样。`width` / `height` 传 `<= 0` 表示该维度未知。
 */
fun rewriteImageKitUrl(url: String, width: Int, height: Int): String =
    HostUtil.imagekitSupport(
        url,
        width = width.toFloat(),
        height = height.toFloat(),
    )

/**
 * Coil 请求拦截器：在拿到请求的**实际目标尺寸**（[Interceptor.Chain.size]）后改写 ImageKit url，
 * 保证同一张封面在大图 / 小图场景使用各自的 ImageKit 变换与缓存 key，同时原图永远不会被拉进内存。
 */
class ImageKitRewriteInterceptor(
    private val rewrite: (url: String, width: Int, height: Int) -> String = ::rewriteImageKitUrl,
) : Interceptor {

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val data = request.data
        if (data is String && data.isNotEmpty()) {
            val size = chain.size
            val width = (size.width as? Dimension.Pixels)?.px ?: 0
            val height = (size.height as? Dimension.Pixels)?.px ?: 0
            val rewritten = rewrite(data, width, height)
            if (rewritten != data) {
                return chain.withRequest(request.newBuilder().data(rewritten).build()).proceed()
            }
        }
        return chain.proceed()
    }
}

/**
 * 单例 Coil [ImageLoader]：复用 Hilt 提供的默认 OkHttpClient（含 Cookie / User-Agent），
 * 因此图片请求与接口请求共享会话与连接池，不额外新建网络栈。
 */
@OptIn(ExperimentalCoilApi::class)
@Singleton
class ManaImageLoader @Inject constructor(
    @ApplicationContext context: Context,
    okHttpClient: OkHttpClient,
) {

    private val networkScheduler = LifoPermitScheduler(LifoPermitScheduler.DEFAULT_NETWORK_PERMITS)
    private val decoderDispatcher = createLifoDecoderDispatcher()

    val imageLoader: ImageLoader = ImageLoader.Builder(context)
        .components {
            add(ImageKitRewriteInterceptor())
            add(
                NetworkFetcher.Factory(
                    networkClient = {
                        LifoNetworkClient(
                            delegate = okHttpClient.asNetworkClient(),
                            scheduler = networkScheduler,
                        )
                    },
                    cacheStrategy = { CacheStrategy.DEFAULT },
                    connectivityChecker = ::ConnectivityChecker,
                ),
            )
        }
        .decoderCoroutineContext(decoderDispatcher)
        .build()

    companion object {
        /**
         * 从任意 Compose 上下文取进程级 [ImageLoader]。
         *
         * 用 Hilt EntryPoint 而不是构造新 loader，确保所有页面共用同一个实例与缓存。
         */
        @JvmStatic
        fun imageLoader(context: Context): ImageLoader =
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                ManaImageLoaderEntryPoint::class.java,
            ).manaImageLoader().imageLoader
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ManaImageLoaderEntryPoint {
    fun manaImageLoader(): ManaImageLoader
}
