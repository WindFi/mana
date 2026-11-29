package me.sunzheng.mana.ui.image

import android.content.Context
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.intercept.Interceptor
import coil3.network.NetworkClient
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkRequestBody
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import coil3.network.NetworkFetcher
import coil3.request.ImageResult
import coil3.size.Dimension
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import me.sunzheng.mana.utils.HostUtil
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer
import okio.ByteString
import java.io.IOException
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
 * 基于 App 既有 OkHttp 3.x 栈实现的 Coil [NetworkClient]。
 *
 * 为什么不直接用 `coil-network-okhttp`：该工件 3.x 编在 OkHttp 4.12 上，会把工程里的 OkHttp 从
 * 3.14 顶到 4.12，而 4.x 把既有代码用到的 `request.headers()` / `response.code()` 等 Java 风格方法
 * 标成 `DeprecationLevel.ERROR`，会让 MANA-13 范围外的既有页面无法编译。这里只移植 Coil 的
 * 请求 / 响应适配（约 100 行），网络栈继续复用 Hilt 提供的默认 OkHttpClient（含 Cookie、UA、连接池）。
 */
internal class OkHttpNetworkClient(
    private val callFactory: Call.Factory,
) : NetworkClient {

    override suspend fun <T> executeRequest(
        request: NetworkRequest,
        block: suspend (response: NetworkResponse) -> T,
    ): T = callFactory.newCall(request.toOkHttpRequest()).await().use { response ->
        block(response.toNetworkResponse())
    }
}

private suspend fun NetworkRequest.toOkHttpRequest(): Request {
    val okHttpHeaders = Headers.Builder().apply {
        headers.asMap().forEach { (name, values) ->
            values.forEach { value -> addUnsafeNonAscii(name, value) }
        }
    }.build()
    return Request.Builder()
        .url(url)
        .method(method, body?.readBytes())
        .headers(okHttpHeaders)
        .build()
}

private suspend fun NetworkRequestBody.readBytes(): RequestBody {
    val buffer = Buffer()
    writeTo(buffer)
    val bytes: ByteString = buffer.readByteString()
    return RequestBody.create(null as MediaType?, bytes)
}

private fun Response.toNetworkResponse(): NetworkResponse = NetworkResponse(
    code = code(),
    requestMillis = sentRequestAtMillis(),
    responseMillis = receivedResponseAtMillis(),
    headers = headers().toNetworkHeaders(),
    body = body()?.let { responseBody -> NetworkResponseBody(responseBody.source()) },
    delegate = this,
)

private fun Headers.toNetworkHeaders(): NetworkHeaders {
    val headers = NetworkHeaders.Builder()
    for (index in 0 until size()) {
        headers.add(name(index), value(index))
    }
    return headers.build()
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    val callback = object : Callback {
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response)
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!call.isCanceled()) {
                continuation.resumeWithException(e)
            }
        }
    }
    enqueue(callback)
    continuation.invokeOnCancellation { cancel() }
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

    private val networkClient = OkHttpNetworkClient(okHttpClient)

    val imageLoader: ImageLoader = ImageLoader.Builder(context)
        .components {
            add(ImageKitRewriteInterceptor())
            add(NetworkFetcher.Factory(networkClient = { networkClient }))
        }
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
