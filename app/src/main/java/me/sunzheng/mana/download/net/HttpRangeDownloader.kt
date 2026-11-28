package me.sunzheng.mana.download.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/** 非 2xx / 非 206/416 的 HTTP 失败; 保留已写入的 `.part` 供后续断点续传. */
class DownloadHttpException(val code: Int) : IOException("unexpected HTTP status $code")

/**
 * HTTP `Range` 断点续传引擎(架构设计文档 section 5.2-2).
 *
 * - 以磁盘 `.part` 真实长度作为续传 offset, 配合 `Range` / `If-Range` 请求;
 * - `206` 追加写, `200` 从 0 覆盖写, `416` 满额判定或清坏重下一次;
 * - 32 KB 缓冲区流式写盘, 进度回调按 `>= 250ms` 或 `>= 1%` 节流;
 * - 正常结束后校验文件长度并原子重命名为正式媒体文件;
 * - 取消 / 失败时**保留** `.part`, 下次可继续.
 *
 * 取消语义(CRer 阻塞项 2): OkHttp 的 `execute()` / socket `read` 是阻塞的, 协程取消
 * 不会自动打断它(最长要等 `readTimeout`). 因此所有请求都经 [executeCancellable] 执行:
 * 当前 Job 完成时立刻 `call.cancel()`, 把阻塞读立即唤醒, 并用 [ensureActive] 把随之
 * 产生的 `IOException` 还原成 `CancellationException`, 避免被上层误记为下载失败.
 */
@Singleton
class HttpRangeDownloader @Inject constructor(
    @Named("download") private val client: OkHttpClient
) {

    companion object {
        /** 服务端未返回有效 Content-Length/Content-Range 总长度时的统一未知值, 与 DownloadTaskEntity.totalBytes 对齐. */
        const val UNKNOWN_TOTAL_BYTES = 0L
        private const val BUFFER_SIZE = 32 * 1024
        private const val PROGRESS_INTERVAL_MS = 250L
        private const val CONTENT_RANGE_FORMAT = "bytes\\s+\\d+-\\d+/(\\d+|\\*)"
        private const val CONTENT_RANGE_UNSATISFIED = "bytes\\s+\\*/(\\d+)"
        private val contentRangeRegex = Regex(CONTENT_RANGE_FORMAT, RegexOption.IGNORE_CASE)
        private val contentRangeUnsatisfiedRegex =
            Regex(CONTENT_RANGE_UNSATISFIED, RegexOption.IGNORE_CASE)
    }

    suspend fun download(
        url: String,
        partFile: File,
        finalFile: File,
        savedEtag: String?,
        savedLastModified: String?,
        onMetadataResolved: (totalBytes: Long, etag: String?, lastModified: String?) -> Unit,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        partFile.parentFile?.mkdirs()
        finalFile.parentFile?.mkdirs()

        var forceFullRestart = false
        var attempt = 0
        while (true) {
            attempt++
            if (attempt > 2) throw IOException("download retry exhausted")

            if (forceFullRestart && partFile.exists()) {
                partFile.delete()
            }
            val offset = if (partFile.exists()) partFile.length() else 0L

            val requestBuilder = Request.Builder().url(url).get()
            if (offset > 0L) {
                requestBuilder.header("Range", "bytes=$offset-")
                val validator = savedEtag ?: savedLastModified
                if (!validator.isNullOrBlank()) {
                    requestBuilder.header("If-Range", validator)
                }
            }

            var needFullRestart = false
            var verifiedTotal = UNKNOWN_TOTAL_BYTES

            executeCancellable(requestBuilder.build()) { response, isActive ->
                when (response.code()) {
                    206 -> {
                        val body = response.body() ?: throw IOException("empty 206 body")
                        // 无 Content-Range 时才用 Content-Length 推导; 长度未知统一归一为
                        // UNKNOWN_TOTAL_BYTES(0L), 避免算出 offset-1 或写入 -1L.
                        val total = parseTotalFromContentRange(response.header("Content-Range"))
                            ?: body.contentLength().takeIf { it > 0L }?.let { offset + it }
                            ?: UNKNOWN_TOTAL_BYTES
                        val etag = response.header("ETag") ?: savedEtag
                        val lastModified = response.header("Last-Modified") ?: savedLastModified
                        verifiedTotal = total
                        onMetadataResolved(total, etag, lastModified)
                        streamToPartFile(
                            body.byteStream(),
                            partFile,
                            append = true,
                            initialBytes = offset,
                            totalBytes = total,
                            isActive = isActive,
                            onProgress = onProgress
                        )
                    }

                    200 -> {
                        // 服务端不支持分段(或文件已更新): 从 0 覆盖写, 避免拼接损坏.
                        val body = response.body() ?: throw IOException("empty 200 body")
                        val total = body.contentLength().takeIf { it > 0L } ?: UNKNOWN_TOTAL_BYTES
                        val etag = response.header("ETag") ?: savedEtag
                        val lastModified = response.header("Last-Modified") ?: savedLastModified
                        verifiedTotal = total
                        onMetadataResolved(total, etag, lastModified)
                        streamToPartFile(
                            body.byteStream(),
                            partFile,
                            append = false,
                            initialBytes = 0L,
                            totalBytes = total,
                            isActive = isActive,
                            onProgress = onProgress
                        )
                    }

                    416 -> {
                        val total = parseUnsatisfiedTotal(response.header("Content-Range"))
                        if (total > 0L && partFile.exists() && partFile.length() >= total) {
                            verifiedTotal = total
                            // 校验值优先取本次响应(可能已刷新), 缺失再回退旧值;
                            // 否则续传时携带的 If-Range 可能永远停留在一个过期值上.
                            onMetadataResolved(
                                total,
                                response.header("ETag") ?: savedEtag,
                                response.header("Last-Modified") ?: savedLastModified
                            )
                            onProgress(partFile.length(), total)
                        } else {
                            needFullRestart = true
                        }
                    }

                    else -> throw DownloadHttpException(response.code())
                }
            }

            if (needFullRestart) {
                forceFullRestart = true
                continue
            }

            val partLength = if (partFile.exists()) partFile.length() else 0L
            if (verifiedTotal > 0L && partLength != verifiedTotal) {
                throw IOException("incomplete download: $partLength/$verifiedTotal")
            }
            if (!partFile.exists() || partLength <= 0L) {
                throw IOException("empty download result")
            }
            onProgress(partLength, if (verifiedTotal > 0L) verifiedTotal else partLength)
            return@withContext atomicMove(partFile, finalFile)
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("unreachable")
    }

    /**
     * 执行一次 OkHttp 调用及其响应体的阻塞读写, 并把"协程取消"翻译成 `Call.cancel()`.
     *
     * 实现要点(CRer 阻塞项 2): `Job.invokeOnCompletion` 只在 Job **结束**时才回调,
     * 无法在取消发生时中断阻塞读; 而 [suspendCancellableCoroutine] 的 continuation 在
     * `initCancellability()` 阶段就注册为父 Job 的子节点, Job 取消会**同步**触发
     * `invokeOnCancellation`, 所以即使当前线程正阻塞在 socket `read` 上,
     * `call.cancel()` 也能立刻把读唤醒.
     *
     * 阻塞读返回后统一用 [CancellableContinuation.isActive] 判定:
     * 已取消就还原成 `CancellationException`, 避免把"取消"记成下载失败.
     */
    private suspend fun <T> executeCancellable(
        request: Request,
        onResponse: (Response, isActive: () -> Boolean) -> T
    ): T = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        if (!continuation.isActive) {
            continuation.cancel()
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation { call.cancel() }
        try {
            val response = call.execute()
            val result = response.use { onResponse(it) { continuation.isActive } }
            continuation.resumeWith(Result.success(result))
        } catch (e: Throwable) {
            // 取消诱导的 IO 异常 / CancellationException 一律按取消语义结束, 不记失败.
            if (continuation.isCancelled) {
                continuation.cancel(e)
            } else {
                continuation.resumeWith(Result.failure(e))
            }
        }
    }

    /**
     * 32 KB 缓冲流式写盘(阻塞实现, 运行在 `Dispatchers.IO`).
     *
     * 写盘前, 写盘后, 回调进度前都检查 [isActive]: 取消一旦发生就立刻停手,
     * 不再写 `.part`, 也不再回写进度(否则暂停态会被迟到回调写回 DOWNLOADING).
     */
    private fun streamToPartFile(
        input: java.io.InputStream,
        partFile: File,
        append: Boolean,
        initialBytes: Long,
        totalBytes: Long,
        isActive: () -> Boolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ) {
        var written = if (append) initialBytes else 0L
        var lastCallbackAt = 0L
        var lastPercent = -1
        val buffer = ByteArray(BUFFER_SIZE)

        fun checkActive() {
            if (!isActive()) throw CancellationException("download cancelled")
        }

        FileOutputStream(partFile, append).use { output ->
            input.use { stream ->
                while (true) {
                    checkActive()
                    val read = stream.read(buffer)
                    if (read == -1) break
                    // 取消可能就发生在上面这次阻塞读期间: 读返回后立刻检查.
                    checkActive()
                    output.write(buffer, 0, read)
                    written += read
                    val percent =
                        if (totalBytes > 0L) ((written * 100L) / totalBytes).toInt() else -1
                    val now = System.currentTimeMillis()
                    val finished = totalBytes > 0L && written >= totalBytes
                    if (now - lastCallbackAt >= PROGRESS_INTERVAL_MS ||
                        percent != lastPercent ||
                        finished
                    ) {
                        output.flush()
                        checkActive()
                        onProgress(written, totalBytes)
                        lastCallbackAt = now
                        lastPercent = percent
                    }
                }
            }
        }
    }

    private fun parseTotalFromContentRange(value: String?): Long? =
        value?.let { contentRangeRegex.find(it)?.groupValues?.getOrNull(1) }
            ?.takeIf { it != "*" && it.isNotBlank() }
            ?.toLongOrNull()

    private fun parseUnsatisfiedTotal(value: String?): Long =
        value?.let { contentRangeUnsatisfiedRegex.find(it)?.groupValues?.getOrNull(1) }
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
            ?: UNKNOWN_TOTAL_BYTES

    private fun atomicMove(partFile: File, finalFile: File): File {
        if (finalFile.exists() && !finalFile.delete()) {
            throw IOException("cannot delete existing target ${finalFile.name}")
        }
        if (partFile.renameTo(finalFile)) return finalFile
        // 某些文件系统(外置存储)rename 会失败, 退化为复制后删除.
        partFile.copyTo(finalFile, overwrite = true)
        // Android 进程没有 JVM 退出钩子, deleteOnExit() 永远不会执行, 直接删.
        partFile.delete()
        return finalFile
    }
}
