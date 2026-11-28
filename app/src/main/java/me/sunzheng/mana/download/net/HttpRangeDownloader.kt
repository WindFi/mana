package me.sunzheng.mana.download.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import me.sunzheng.mana.download.storage.CompletedFileResult
import me.sunzheng.mana.download.storage.DownloadSpacePolicy
import me.sunzheng.mana.download.storage.DownloadTarget
import me.sunzheng.mana.download.storage.FileDownloadTarget
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/** 非 2xx / 非 206/416 的 HTTP 失败; 保留已写入的 `.part` 供后续断点续传. */
class DownloadHttpException(val code: Int) : IOException("unexpected HTTP status $code")

/**
 * HTTP `Range` 断点续传引擎(架构设计文档 section 3.3.4 / T4).
 *
 * - 面向 [DownloadTarget] 抽象支持默认 `File` 与自定义 SAF 双后端, 同时保留 `File` 参数重载兼容既有调用;
 * - 以底层 `.part` 真实长度作为续传 offset, 配合 `Range` / `If-Range` 请求;
 * - `206` 追加写, `200` 从 0 覆盖写, `416` 满额判定或清坏重下一次;
 * - 收到 `206` / `200` 响应头算出真实总长后立即执行 [DownloadSpacePolicy.checkPreflight] 空间核算;
 * - 32 KB 缓冲区流式写盘: 未知长度流每写 4 MB 执行 [DownloadSpacePolicy.checkMidStream],
 *   进度节流点(`>= 250ms` 或 `>= 1%`)实时校验 `.part` 未被第三方删改;
 * - 正常结束后经 [DownloadTarget.finalizeToCompleted] 校验并原子转正;
 * - 取消 / 空间不足 / 权限异常时保留 `.part`, 下次可续传.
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

    /**
     * 兼容既有调用点与存量单测的 `File` 重载, 内部委托给 [FileDownloadTarget].
     */
    suspend fun download(
        url: String,
        partFile: File,
        finalFile: File,
        savedEtag: String?,
        savedLastModified: String?,
        onMetadataResolved: (totalBytes: Long, etag: String?, lastModified: String?) -> Unit,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File {
        val result = download(
            url = url,
            target = FileDownloadTarget(partFile = partFile, finalFile = finalFile),
            savedEtag = savedEtag,
            savedLastModified = savedLastModified,
            onMetadataResolved = onMetadataResolved,
            onProgress = onProgress
        )
        return File(result.finalLocation)
    }

    /**
     * 面向 [DownloadTarget] 的主下载入口(支持默认 `File` 与自定义 SAF 双后端).
     */
    suspend fun download(
        url: String,
        target: DownloadTarget,
        savedEtag: String?,
        savedLastModified: String?,
        activePeersRemainingBytes: () -> Long = { 0L },
        onMetadataResolved: (totalBytes: Long, etag: String?, lastModified: String?) -> Unit,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): CompletedFileResult = withContext(Dispatchers.IO) {
        var forceFullRestart = false
        var attempt = 0
        while (true) {
            attempt++
            if (attempt > 2) throw IOException("download retry exhausted")

            if (forceFullRestart) {
                target.deletePart()
            }
            val currentSnapshot = target.currentPartSnapshot()
            val offset = if (currentSnapshot.exists) currentSnapshot.length else 0L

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

                        val remaining = if (total > 0L) (total - offset).coerceAtLeast(0L) else 0L
                        DownloadSpacePolicy.checkPreflight(
                            availableBytes = target.queryAvailableBytes(),
                            knownRemainingBytes = remaining,
                            activePeersRemainingBytes = activePeersRemainingBytes(),
                            migrationBytes = 0L
                        )

                        streamToPart(
                            input = body.byteStream(),
                            target = target,
                            append = true,
                            initialBytes = offset,
                            totalBytes = total,
                            isActive = isActive,
                            onProgress = onProgress
                        )
                    }

                    200 -> {
                        // 服务端不支持分段(或文件已更新): 先核空间再从 0 覆盖写, 空间不足时完好保留原 .part.
                        val body = response.body() ?: throw IOException("empty 200 body")
                        val total = body.contentLength().takeIf { it > 0L } ?: UNKNOWN_TOTAL_BYTES
                        val etag = response.header("ETag") ?: savedEtag
                        val lastModified = response.header("Last-Modified") ?: savedLastModified
                        verifiedTotal = total
                        onMetadataResolved(total, etag, lastModified)

                        DownloadSpacePolicy.checkPreflight(
                            availableBytes = target.queryAvailableBytes(),
                            knownRemainingBytes = total,
                            activePeersRemainingBytes = activePeersRemainingBytes(),
                            migrationBytes = 0L
                        )

                        streamToPart(
                            input = body.byteStream(),
                            target = target,
                            append = false,
                            initialBytes = 0L,
                            totalBytes = total,
                            isActive = isActive,
                            onProgress = onProgress
                        )
                    }

                    416 -> {
                        val total = parseUnsatisfiedTotal(response.header("Content-Range"))
                        val snap = target.currentPartSnapshot()
                        if (total > 0L && snap.exists && snap.length >= total) {
                            verifiedTotal = total
                            // 校验值优先取本次响应(可能已刷新), 缺失再回退旧值;
                            // 否则续传时携带的 If-Range 可能永远停留在一个过期值上.
                            onMetadataResolved(
                                total,
                                response.header("ETag") ?: savedEtag,
                                response.header("Last-Modified") ?: savedLastModified
                            )
                            onProgress(snap.length, total)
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

            val completedSnapshot = target.currentPartSnapshot()
            val partLength = if (completedSnapshot.exists) completedSnapshot.length else 0L
            if (verifiedTotal > 0L && partLength != verifiedTotal) {
                throw IOException("incomplete download: $partLength/$verifiedTotal")
            }
            if (!completedSnapshot.exists || partLength <= 0L) {
                throw IOException("empty download result")
            }
            onProgress(partLength, if (verifiedTotal > 0L) verifiedTotal else partLength)
            return@withContext target.finalizeToCompleted(verifiedTotal)
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("unreachable")
    }

    /**
     * 执行一次 OkHttp 调用及其响应体的阻塞读写, 并把"协程取消"翻译成 `Call.cancel()`.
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
            if (continuation.isCancelled || e is CancellationException) {
                continuation.cancel(e)
            } else {
                continuation.resumeWith(Result.failure(e))
            }
        }
    }

    /**
     * 32 KB 缓冲流式写盘(阻塞实现, 运行在 IO 线程):
     * - 未知总长流每累计写入 4 MB 复检 32 MB 安全水位;
     * - 每次进度节流点调用 [me.sunzheng.mana.download.storage.PartWriteSession.checkAliveAndIntegrity]
     *   实时检测第三方删改 `.part`.
     */
    private fun streamToPart(
        input: java.io.InputStream,
        target: DownloadTarget,
        append: Boolean,
        initialBytes: Long,
        totalBytes: Long,
        isActive: () -> Boolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ) {
        val startOffset = if (append) initialBytes else 0L
        var written = startOffset
        var lastCallbackAt = 0L
        var lastPercent = -1
        var bytesSinceSpaceCheck = 0L
        val buffer = ByteArray(BUFFER_SIZE)

        fun checkActive() {
            if (!isActive()) throw CancellationException("download cancelled")
        }

        target.openPartSession(append = append, expectedOffset = startOffset).use { session ->
            input.use { stream ->
                while (true) {
                    checkActive()
                    val read = stream.read(buffer)
                    if (read == -1) break
                    // 取消可能就发生在上面这次阻塞读期间: 读返回后立刻检查.
                    checkActive()
                    val nextWritten = written + read
                    val percent =
                        if (totalBytes > 0L) ((nextWritten * 100L) / totalBytes).toInt() else -1
                    val now = System.currentTimeMillis()
                    val finished = totalBytes > 0L && nextWritten >= totalBytes
                    val shouldThrottleEmit = now - lastCallbackAt >= PROGRESS_INTERVAL_MS ||
                        percent != lastPercent ||
                        finished

                    // 写盘前在节流点核验底层 .part 存活与长度, 防止外部截断后非追加句柄写入制造稀疏空洞.
                    if (shouldThrottleEmit && written > startOffset) {
                        session.checkAliveAndIntegrity(written)
                    }

                    session.write(buffer, 0, read)
                    written = nextWritten

                    if (totalBytes <= UNKNOWN_TOTAL_BYTES) {
                        bytesSinceSpaceCheck += read
                        if (bytesSinceSpaceCheck >= DownloadSpacePolicy.STREAM_SPACE_CHECK_BYTES) {
                            bytesSinceSpaceCheck = 0L
                            session.flush()
                            checkActive()
                            DownloadSpacePolicy.checkMidStream(target.queryAvailableBytes())
                        }
                    }

                    if (shouldThrottleEmit) {
                        session.flush()
                        checkActive()
                        session.checkAliveAndIntegrity(written)
                        onProgress(written, totalBytes)
                        lastCallbackAt = now
                        lastPercent = percent
                    }
                }
                session.flush()
                checkActive()
                session.checkAliveAndIntegrity(written)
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
}
