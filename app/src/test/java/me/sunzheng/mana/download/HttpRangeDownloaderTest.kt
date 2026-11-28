package me.sunzheng.mana.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.download.net.HttpRangeDownloader
import me.sunzheng.mana.download.storage.DownloadSpacePolicy
import me.sunzheng.mana.download.storage.DownloadTarget
import me.sunzheng.mana.download.storage.ExternalFileTamperedException
import me.sunzheng.mana.download.storage.FileDownloadTarget
import me.sunzheng.mana.download.storage.InsufficientStorageClassifier
import me.sunzheng.mana.download.storage.InsufficientStorageException
import me.sunzheng.mana.download.storage.PartWriteSession
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * AC-T2 的端到端覆盖: 用 JDK `java.net.ServerSocket` 起一个极简本地 HTTP 服务,
 * 模拟 `206` 断点续传, `200` 全量回退, `416` 已满额, 以及中途取消保留 `.part`.
 *
 * 不依赖 MockWebServer / JDK HttpServer 模块, 纯 `java.base`, 保证 JVM 单测可直接跑.
 */
class HttpRangeDownloaderTest {

    private lateinit var server: TestHttpServer
    private lateinit var tempDir: File
    private lateinit var downloader: HttpRangeDownloader
    private val urlRef = AtomicReference<String>()

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("mana-range-test").toFile()
        downloader = HttpRangeDownloader(OkHttpClient())
    }

    @After
    fun tearDown() {
        if (::server.isInitialized) server.close()
        tempDir.deleteRecursively()
    }

    private fun serve(responder: (TestRequest, OutputStream) -> Unit) {
        server = TestHttpServer(responder)
        urlRef.set("http://127.0.0.1:${server.port}/media")
    }

    private fun content(size: Int = 200_000): ByteArray =
        ByteArray(size) { index -> (index % 251).toByte() }

    private fun partFile(): File =
        File(File(tempDir, "episode-1"), "video.part").apply { parentFile?.mkdirs() }

    private fun finalFile(): File = File(File(tempDir, "episode-1"), "video.mp4")

    private suspend fun download(part: File) = downloader.download(
            url = urlRef.get(),
            partFile = part,
            finalFile = finalFile(),
            savedEtag = null,
            savedLastModified = null,
        onMetadataResolved = { _, _, _ -> },
        onProgress = { _, _ -> }
    )

    @Test(timeout = 20_000)
    fun `server returns 206 resumes from existing part file`() {
        val full = content()
        val offset = 80_000
        val part = partFile()
        part.writeBytes(full.copyOfRange(0, offset))

        serve { request, output ->
            assertEquals("bytes=$offset-", request.headers["range"])
            val rest = full.copyOfRange(offset, full.size)
            output.writeResponse(
                status = 206,
                headers = mapOf(
                    "Content-Range" to "bytes $offset-${full.size - 1}/${full.size}",
                    "ETag" to "\"v1\""
                ),
                body = rest
            )
        }

        val downloaded = runBlocking { download(part) }

        assertArrayEquals(full, downloaded.readBytes())
        assertEquals(full.size.toLong(), downloaded.length())
        assertFalse(part.exists())
    }

    @Test(timeout = 20_000)
    fun `server returns 200 rewrites from zero instead of appending`() {
        val full = content(120_000)
        val part = partFile()
        // 模拟上一次失败留下的半截/脏数据(比正式文件短且内容不同)
        part.writeBytes(ByteArray(20_000) { 0x5A })

        serve { _, output ->
            output.writeResponse(status = 200, body = full)
        }

        val downloaded = runBlocking { download(part) }

        assertArrayEquals(full, downloaded.readBytes())
        assertFalse(part.exists())
    }

    @Test(timeout = 20_000)
    fun `server returns 416 treated as already complete`() {
        val full = content(50_000)
        val part = partFile()
        part.writeBytes(full)

        serve { _, output ->
            output.writeResponseHeaders(
                status = 416,
                contentLength = 0,
                headers = mapOf("Content-Range" to "bytes */${full.size}")
            )
        }

        val downloaded = runBlocking { download(part) }

        assertArrayEquals(full, downloaded.readBytes())
        assertFalse(part.exists())
    }

    @Test(timeout = 20_000)
    fun `cancellation keeps partial part file for resume`() {
        val full = content(300_000)
        serve { _, output ->
            output.writeResponseHeaders(status = 200, contentLength = full.size.toLong())
            output.write(full, 0, 100_000)
            output.flush()
            Thread.sleep(600)
            output.write(full, 100_000, full.size - 100_000)
        }

        val part = partFile()
        runBlocking {
            val job = launch(Dispatchers.IO) { download(part) }
            delay(300)
            job.cancelAndJoin()
        }

        assertTrue(part.exists())
        assertTrue(part.length() >= 1L)
        assertTrue(part.length() < full.size)
        assertFalse(finalFile().exists())
    }

    /**
     * CRer 阻塞项 2 的回归用例: 协程取消必须立刻打断阻塞中的 socket read.
     *
     * 服务端发完响应头与一部分 body 后就停住不写, 客户端会阻塞在 `read` 上.
     * 修复前 `Call.execute()` 不响应取消, `cancelAndJoin()` 只能等 readTimeout(默认 10s)
     * 或服务端主动断开; 修复后(Job 完成时 `Call.cancel()`)应在亚秒级返回.
     */
    @Test(timeout = 30_000)
    fun `cancellation interrupts a stalled body read without waiting read timeout`() {
        val full = content(400_000)
        serve { _, output ->
            output.writeResponseHeaders(status = 200, contentLength = full.size.toLong())
            output.write(full, 0, 60_000)
            output.flush()
            // 之后不再写: 客户端阻塞在 socket read 上(OkHttp 默认 readTimeout = 10s)
            Thread.sleep(8_000)
        }

        val part = partFile()
        val elapsedMs = runBlocking {
            val startedAt = System.currentTimeMillis()
            val job = launch(Dispatchers.IO) { download(part) }
            delay(400)
            job.cancelAndJoin()
            System.currentTimeMillis() - startedAt
        }

        assertTrue(
            "cancelAndJoin 花了 ${elapsedMs}ms, 取消没有打断阻塞读",
            elapsedMs < 3_000L
        )
        assertTrue("取消后必须保留 .part 供续传", part.exists())
        assertFalse(finalFile().exists())
    }

    /**
     * CRer 非阻塞建议 5 的回归用例: `416` 分支优先采用本次响应下发的校验值,
     * 否则续传时携带的 `If-Range` 会一直停留在过期值上.
     */
    @Test(timeout = 20_000)
    fun `416 refreshes validators from response headers`() {
        val full = content(40_000)
        val part = partFile()
        part.writeBytes(full)
        var metadata: Triple<Long, String?, String?>? = null

        serve { _, output ->
            output.writeResponseHeaders(
                status = 416,
                contentLength = 0,
                headers = mapOf(
                    "Content-Range" to "bytes */${full.size}",
                    "ETag" to "\"v2\"",
                    "Last-Modified" to "Wed, 21 Oct 2015 07:28:00 GMT"
                )
            )
        }

        val downloaded = runBlocking {
            downloader.download(
                url = urlRef.get(),
                partFile = part,
                finalFile = finalFile(),
                savedEtag = "\"v1\"",
                savedLastModified = null,
                onMetadataResolved = { total, etag, lastModified ->
                    metadata = Triple(total, etag, lastModified)
                },
                onProgress = { _, _ -> }
            )
        }

        assertEquals(full.size.toLong(), metadata?.first)
        assertEquals("\"v2\"", metadata?.second)
        assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", metadata?.third)
        assertArrayEquals(full, downloaded.readBytes())
    }

    @Test(timeout = 20_000)
    fun `unknown content length reports zero totalBytes consistently`() {
        val full = content(90_000)
        val part = partFile()
        val reportedMetadataTotals = mutableListOf<Long>()
        val reportedProgressTotals = mutableListOf<Long>()

        serve { _, output ->
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Connection: close\r\n")
                append("Transfer-Encoding: chunked\r\n\r\n")
            }
            output.write(headers.toByteArray(Charsets.ISO_8859_1))
            val chunkSize = 30_000
            var offset = 0
            while (offset < full.size) {
                val len = minOf(chunkSize, full.size - offset)
                output.write("${Integer.toHexString(len)}\r\n".toByteArray(Charsets.ISO_8859_1))
                output.write(full, offset, len)
                output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()
                offset += len
            }
            output.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            output.flush()
        }

        val downloaded = runBlocking {
            downloader.download(
                url = urlRef.get(),
                partFile = part,
                finalFile = finalFile(),
                savedEtag = null,
                savedLastModified = null,
                onMetadataResolved = { total, _, _ -> reportedMetadataTotals.add(total) },
                onProgress = { _, total -> reportedProgressTotals.add(total) }
            )
        }

        assertEquals(listOf(HttpRangeDownloader.UNKNOWN_TOTAL_BYTES), reportedMetadataTotals)
        assertTrue(reportedProgressTotals.none { it < 0L })
        assertEquals(full.size.toLong(), reportedProgressTotals.last())
        assertArrayEquals(full, downloaded.readBytes())
    }

    @Test(timeout = 20_000)
    fun `response header preflight blocks insufficient space and preserves existing part`() {
        val full = content(200_000)
        val offset = 40_000
        val prefix = full.copyOfRange(0, offset)
        val part = partFile()
        part.writeBytes(prefix)

        serve { _, output ->
            val rest = full.copyOfRange(offset, full.size)
            output.writeResponse(
                status = 206,
                headers = mapOf(
                    "Content-Range" to "bytes $offset-${full.size - 1}/${full.size}",
                    "ETag" to "\"v1\""
                ),
                body = rest
            )
        }

        val lowSpaceBytes = 10L * 1024L * 1024L
        val target = FileDownloadTarget(
            partFile = part,
            finalFile = finalFile(),
            availableBytesProvider = { lowSpaceBytes }
        )

        try {
            runBlocking {
                downloader.download(
                    url = urlRef.get(),
                    target = target,
                    savedEtag = null,
                    savedLastModified = null,
                    onMetadataResolved = { _, _, _ -> },
                    onProgress = { _, _ -> }
                )
            }
            fail("Expected InsufficientStorageException on response header preflight")
        } catch (e: InsufficientStorageException) {
            assertEquals(lowSpaceBytes, e.availableBytes)
            assertTrue(e.requiredBytes > lowSpaceBytes)
        }

        assertTrue("Existing .part must be preserved on low space preflight", part.exists())
        assertArrayEquals(prefix, part.readBytes())
        assertFalse(finalFile().exists())
    }

    @Test(timeout = 30_000)
    fun `unknown length stream triggers 4MB mid stream low space check and keeps part`() {
        val totalStreamSize = (5L * 1024L * 1024L).toInt()
        val chunk = ByteArray(64 * 1024) { 0x3A }
        val part = partFile()
        val availableBytes = AtomicLong(100L * 1024L * 1024L)

        serve { _, output ->
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Connection: close\r\n")
                append("Transfer-Encoding: chunked\r\n\r\n")
            }
            output.write(headers.toByteArray(Charsets.ISO_8859_1))
            var sent = 0
            while (sent < totalStreamSize) {
                val len = minOf(chunk.size, totalStreamSize - sent)
                output.write("${Integer.toHexString(len)}\r\n".toByteArray(Charsets.ISO_8859_1))
                output.write(chunk, 0, len)
                output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()
                sent += len
            }
            output.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            output.flush()
        }

        val target = FileDownloadTarget(
            partFile = part,
            finalFile = finalFile(),
            availableBytesProvider = {
                // 写入超过 3 MB 后模拟剩余空间跌破 32 MB 安全水位, 触发 4 MB 流式巡检拦截
                if (part.exists() && part.length() >= 3L * 1024L * 1024L) {
                    10L * 1024L * 1024L
                } else {
                    availableBytes.get()
                }
            }
        )

        try {
            runBlocking {
                downloader.download(
                    url = urlRef.get(),
                    target = target,
                    savedEtag = null,
                    savedLastModified = null,
                    onMetadataResolved = { _, _, _ -> },
                    onProgress = { _, _ -> }
                )
            }
            fail("Expected InsufficientStorageException during 4MB unknown-length space check")
        } catch (e: InsufficientStorageException) {
            assertEquals(DownloadSpacePolicy.SAFETY_RESERVE_BYTES, e.requiredBytes)
            assertEquals(10L * 1024L * 1024L, e.availableBytes)
        }

        assertTrue(part.exists())
        assertTrue(
            "Part file should keep >= 4MB already written bytes, got ${part.length()}",
            part.length() >= DownloadSpacePolicy.STREAM_SPACE_CHECK_BYTES
        )
        assertTrue(part.length() < totalStreamSize.toLong())
        assertFalse(finalFile().exists())
    }

    @Test(timeout = 20_000)
    fun `mid stream ENOSPC write failure preserves already written part bytes`() {
        val full = content(200_000)
        val part = partFile()
        val failAfterBytes = 64 * 1024L

        serve { _, output ->
            output.writeResponse(status = 200, body = full)
        }

        val delegate = FileDownloadTarget(
            partFile = part,
            finalFile = finalFile(),
            availableBytesProvider = { 500L * 1024L * 1024L }
        )
        val enospcTarget = object : DownloadTarget by delegate {
            override fun openPartSession(append: Boolean, expectedOffset: Long): PartWriteSession {
                val baseSession = delegate.openPartSession(append, expectedOffset)
                return object : PartWriteSession by baseSession {
                    private var writtenCount = 0L

                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        val remainingAllowed = failAfterBytes - writtenCount
                        if (remainingAllowed <= 0L) {
                            throw IOException("write failed: ENOSPC (No space left on device)")
                        }
                        val toWrite = minOf(length.toLong(), remainingAllowed).toInt()
                        baseSession.write(buffer, offset, toWrite)
                        writtenCount += toWrite
                        if (toWrite < length) {
                            baseSession.flush()
                            throw IOException("write failed: ENOSPC (No space left on device)")
                        }
                    }
                }
            }
        }

        try {
            runBlocking {
                downloader.download(
                    url = urlRef.get(),
                    target = enospcTarget,
                    savedEtag = null,
                    savedLastModified = null,
                    onMetadataResolved = { _, _, _ -> },
                    onProgress = { _, _ -> }
                )
            }
            fail("Expected IOException simulating ENOSPC")
        } catch (e: IOException) {
            assertTrue(InsufficientStorageClassifier.isInsufficientStorage(e))
        }

        assertTrue(part.exists())
        assertEquals(failAfterBytes, part.length())
        assertArrayEquals(full.copyOfRange(0, failAfterBytes.toInt()), part.readBytes())
        assertFalse(finalFile().exists())
    }

    @Test(timeout = 20_000)
    fun `mid stream external deletion and truncation abort with ExternalFileTamperedException`() {
        val full = content(300_000)

        // 子场景 1: 下载进行中第三方删除 .part -> 立即抛 ExternalFileTamperedException(deleted = true)
        val deletedPart = File(File(tempDir, "ep-tamper-del"), "video.part").apply {
            parentFile?.mkdirs()
        }
        val deletedFinal = File(deletedPart.parentFile, "video.mp4")
        val deletedOnce = AtomicBoolean(false)

        serve { _, output ->
            output.writeResponseHeaders(status = 200, contentLength = full.size.toLong())
            var sent = 0
            while (sent < full.size) {
                val len = minOf(32_768, full.size - sent)
                output.write(full, sent, len)
                output.flush()
                sent += len
                Thread.sleep(30)
            }
        }

        try {
            runBlocking {
                downloader.download(
                    url = urlRef.get(),
                    target = FileDownloadTarget(
                        partFile = deletedPart,
                        finalFile = deletedFinal,
                        availableBytesProvider = { 500L * 1024L * 1024L }
                    ),
                    savedEtag = null,
                    savedLastModified = null,
                    onMetadataResolved = { _, _, _ -> },
                    onProgress = { downloaded, _ ->
                        if (downloaded > 0L && deletedOnce.compareAndSet(false, true)) {
                            deletedPart.delete()
                        }
                    }
                )
            }
            fail("Expected ExternalFileTamperedException on external delete")
        } catch (e: ExternalFileTamperedException) {
            assertTrue(e.deleted)
        }
        assertFalse(deletedFinal.exists())
        server.close()

        // 子场景 2: 下载进行中第三方截断 .part -> 立即抛 ExternalFileTamperedException(deleted = false)
        val truncatedPart = File(File(tempDir, "ep-tamper-trunc"), "video.part").apply {
            parentFile?.mkdirs()
        }
        val truncatedFinal = File(truncatedPart.parentFile, "video.mp4")
        val truncatedOnce = AtomicBoolean(false)

        serve { _, output ->
            output.writeResponseHeaders(status = 200, contentLength = full.size.toLong())
            var sent = 0
            while (sent < full.size) {
                val len = minOf(32_768, full.size - sent)
                output.write(full, sent, len)
                output.flush()
                sent += len
                Thread.sleep(30)
            }
        }

        try {
            runBlocking {
                downloader.download(
                    url = urlRef.get(),
                    target = FileDownloadTarget(
                        partFile = truncatedPart,
                        finalFile = truncatedFinal,
                        availableBytesProvider = { 500L * 1024L * 1024L }
                    ),
                    savedEtag = null,
                    savedLastModified = null,
                    onMetadataResolved = { _, _, _ -> },
                    onProgress = { downloaded, _ ->
                        if (downloaded >= 32_768L && truncatedOnce.compareAndSet(false, true)) {
                            FileOutputStream(truncatedPart, false).use { ext ->
                                ext.write(ByteArray(16) { 0x01 })
                                ext.flush()
                            }
                        }
                    }
                )
            }
            fail("Expected ExternalFileTamperedException on external truncation")
        } catch (e: ExternalFileTamperedException) {
            assertFalse(e.deleted)
        }
        assertFalse(truncatedFinal.exists())
    }

    // ------------------------------------------------------------------ 极简 HTTP 服务

    private data class TestRequest(val path: String, val headers: Map<String, String>)

    private class TestHttpServer(private val responder: (TestRequest, OutputStream) -> Unit) :
        AutoCloseable {

        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

        @Volatile
        private var running = true

        val port: Int
            get() = serverSocket.localPort

        private val acceptor = Thread {
            while (running) {
                val client = try {
                    serverSocket.accept()
                } catch (e: Exception) {
                    break
                }
                Thread {
                    handle(client)
                }.apply {
                    isDaemon = true
                    start()
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun handle(client: Socket) {
            try {
                val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val requestLine = reader.readLine() ?: return
                val path = requestLine.split(" ").getOrElse(1) { "/" }
                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val separator = line.indexOf(':')
                    if (separator > 0) {
                        headers[line.substring(0, separator).trim().lowercase()] =
                            line.substring(separator + 1).trim()
                    }
                }
                val output = client.getOutputStream()
                responder(TestRequest(path, headers), output)
                output.flush()
            } catch (ignored: Exception) {
                // 客户端取消 / 断开时写响应会抛异常, 测试无需处理
            } finally {
                runCatching { client.close() }
            }
        }

        override fun close() {
            running = false
            runCatching { serverSocket.close() }
        }
    }

    private fun OutputStream.writeResponse(
        status: Int,
        body: ByteArray,
        headers: Map<String, String> = emptyMap()
    ) {
        writeResponseHeaders(status, body.size.toLong(), headers)
        write(body)
        flush()
    }

    private fun OutputStream.writeResponseHeaders(
        status: Int,
        contentLength: Long,
        headers: Map<String, String> = emptyMap()
    ) {
        val builder = StringBuilder()
        builder.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
        builder.append("Connection: close\r\n")
        headers.forEach { (key, value) ->
            builder.append(key).append(": ").append(value).append("\r\n")
        }
        builder.append("Content-Length: ").append(contentLength).append("\r\n\r\n")
        write(builder.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        206 -> "Partial Content"
        416 -> "Range Not Satisfiable"
        else -> "Unknown"
    }
}
