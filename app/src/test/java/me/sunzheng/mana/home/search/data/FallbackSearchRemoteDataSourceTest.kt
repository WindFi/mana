package me.sunzheng.mana.home.search.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.home.search.data.remote.BangumiSearchApi
import me.sunzheng.mana.home.search.data.remote.FallbackSearchRemoteDataSource
import me.sunzheng.mana.home.search.data.remote.LogcatSearchTelemetry
import me.sunzheng.mana.home.search.data.remote.MiraSearchRemoteDataSource
import me.sunzheng.mana.home.search.data.remote.SearchApiEndpoint
import me.sunzheng.mana.home.search.data.remote.SearchApiEndpointProvider
import me.sunzheng.mana.home.search.data.remote.SearchHostNormalizer
import me.sunzheng.mana.home.search.data.remote.SearchHostTelemetryHasher
import me.sunzheng.mana.home.search.domain.SearchError
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRemoteResult
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class FallbackSearchRemoteDataSourceTest {

    private val servers = mutableListOf<LocalHttpServer>()

    @After
    fun tearDown() {
        servers.forEach { it.close() }
        servers.clear()
    }

    private fun startServer(
        readTimeoutMs: Long = 2000L,
        handler: (String, OutputStream) -> Unit,
    ): Pair<LocalHttpServer, SearchApiEndpointProvider> {
        val srv = LocalHttpServer(handler)
        servers.add(srv)
        val baseUrl = "http://127.0.0.1:${srv.port}/"
        val client = OkHttpClient.Builder()
            .connectTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val api = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(BangumiSearchApi::class.java)
        val normalized = SearchHostNormalizer.normalize(baseUrl)!!
        val provider = object : SearchApiEndpointProvider {
            override fun currentEndpoint(): SearchApiEndpoint =
                SearchApiEndpoint(normalizedHost = normalized, api = api)
        }
        return srv to provider
    }

    @Test(timeout = 10_000)
    fun `404 falls back to legacy api in same call caches host for 30m and re probes after ttl`() = runBlocking {
        val requestedPaths = CopyOnWriteArrayList<String>()
        var primaryStatus = 404
        val legacyId = UUID.randomUUID().toString()
        val primaryId = UUID.randomUUID().toString()

        val (srv, provider) = startServer { path, out ->
            requestedPaths.add(path)
            when {
                path.startsWith("/api/v2/bangumi") -> {
                    if (primaryStatus == 200) {
                        out.writeJson(
                            200,
                            """{"total":1,"data":[{"id":"$primaryId","bgmId":1,"name":"Primary","nameCn":"新版","summary":""}]}""",
                        )
                    } else {
                        out.writeJson(primaryStatus, """{"error":"not found"}""")
                    }
                }

                path.startsWith("/api/home/bangumi") -> {
                    out.writeJson(
                        200,
                        """{"total":1,"data":[{"id":"$legacyId","bgm_id":2,"name":"Legacy","name_cn":"旧版","summary":"","type":2,"eps":12}]}""",
                    )
                }

                else -> out.writeJson(400, "{}")
            }
        }

        val logs = CopyOnWriteArrayList<String>()
        val telemetry = LogcatSearchTelemetry { level, tag, msg ->
            logs.add("$level/$tag:$msg")
        }
        val clock = AtomicLong(1_000_000L)
        val fallback = FallbackSearchRemoteDataSource(
            primary = MiraSearchRemoteDataSource(provider),
            endpointProvider = provider,
            telemetry = telemetry,
            clockMillis = clock::get,
        )

        // First call: hits /api/v2/bangumi -> 404 -> transparently falls back to /api/home/bangumi
        val first = fallback.search(SearchQueryParams("mana"), offset = 15)
        assertTrue(first is SearchRemoteResult.Success)
        val firstSuccess = first as SearchRemoteResult.Success
        assertTrue(firstSuccess.usedLegacyFallback)
        assertEquals(legacyId, firstSuccess.items.single().id.toString())
        assertEquals(2, requestedPaths.size)
        assertEquals("/api/v2/bangumi", requestedPaths[0].substringBefore("?"))
        assertTrue(requestedPaths[1].startsWith("/api/home/bangumi"))
        assertTrue(requestedPaths[1].contains("page=2"))
        assertTrue(requestedPaths[1].contains("count=15"))
        assertTrue(requestedPaths[1].contains("order_by=air_date"))
        assertTrue(requestedPaths[1].contains("name=mana"))

        // Second call within 30m TTL: goes directly to legacy without hitting /api/v2/bangumi
        requestedPaths.clear()
        clock.addAndGet(10 * 60 * 1000L)
        val second = fallback.search(SearchQueryParams("mana"), offset = 0)
        assertTrue(second is SearchRemoteResult.Success)
        assertTrue((second as SearchRemoteResult.Success).usedLegacyFallback)
        assertEquals(1, requestedPaths.size)
        assertTrue(requestedPaths.single().startsWith("/api/home/bangumi"))

        // After 30m TTL expires: re-probes /api/v2/bangumi and recovers when server upgraded to 200
        requestedPaths.clear()
        primaryStatus = 200
        clock.addAndGet(21 * 60 * 1000L)
        val third = fallback.search(SearchQueryParams("mana"), offset = 0)
        assertTrue(third is SearchRemoteResult.Success)
        val thirdSuccess = third as SearchRemoteResult.Success
        assertFalse(thirdSuccess.usedLegacyFallback)
        assertEquals(primaryId, thirdSuccess.items.single().id.toString())
        assertEquals(1, requestedPaths.size)
        assertEquals("/api/v2/bangumi", requestedPaths.single().substringBefore("?"))

        // Verify telemetry logs: contains expected events, 8-char hostHash, and ZERO plaintext host/port/url
        val expectedHash = SearchHostTelemetryHasher.hashHost("http://127.0.0.1:${srv.port}")
        assertEquals(8, expectedHash.length)
        assertTrue(logs.any { it.contains("search_api_fallback_triggered") && it.contains("hostHash=$expectedHash") })
        assertTrue(logs.any { it.contains("search_api_legacy_served") && it.contains("hostHash=$expectedHash") })
        logs.forEach { log ->
            assertFalse("Telemetry leaked IP host: $log", log.contains("127.0.0.1"))
            assertFalse("Telemetry leaked port: $log", log.contains(":${srv.port}"))
            assertFalse("Telemetry leaked URL scheme: $log", log.contains("http://"))
        }
    }

    @Test(timeout = 10_000)
    fun `405 also triggers legacy fallback and applies client side filter while keeping rawCount`() = runBlocking {
        val anime12 = UUID.randomUUID().toString()
        val real24 = UUID.randomUUID().toString()
        val (_, provider) = startServer { path, out ->
            if (path.startsWith("/api/v2/bangumi")) {
                out.writeJson(405, """{"error":"method not allowed"}""")
            } else {
                out.writeJson(
                    200,
                    """{"total":2,"data":[
                        {"id":"$anime12","bgm_id":1,"name":"Anime12","type":2,"eps":12},
                        {"id":"$real24","bgm_id":2,"name":"Real24","type":6,"eps":24}
                    ]}""",
                )
            }
        }
        val logs = CopyOnWriteArrayList<String>()
        val fallback = FallbackSearchRemoteDataSource(
            primary = MiraSearchRemoteDataSource(provider),
            endpointProvider = provider,
            telemetry = LogcatSearchTelemetry { _, _, msg -> logs.add(msg) },
        )

        val result = fallback.search(
            params = SearchQueryParams(keyword = "test", type = SearchItemType.ANIME, eps = 12),
            offset = 0,
        )

        assertTrue(result is SearchRemoteResult.Success)
        val success = result as SearchRemoteResult.Success
        assertTrue(success.usedLegacyFallback)
        assertEquals(2, success.rawCount)
        assertEquals(listOf(UUID.fromString(anime12)), success.items.map { it.id })
        assertTrue(logs.any { it.contains("httpCode=405") })
    }

    @Test(timeout = 10_000)
    fun `401 403 500 and network timeout never fall back or cache legacy`() = runBlocking {
        val requestedPaths = CopyOnWriteArrayList<String>()
        val statusCode = AtomicReference(401)

        val (_, provider) = startServer(readTimeoutMs = 200L) { path, out ->
            requestedPaths.add(path)
            val code = statusCode.get()
            if (code == -1) {
                Thread.sleep(600L)
            } else {
                out.writeJson(code, """{"error":"fail"}""")
            }
        }

        val fallback = FallbackSearchRemoteDataSource(
            primary = MiraSearchRemoteDataSource(provider),
            endpointProvider = provider,
            telemetry = LogcatSearchTelemetry { _, _, _ -> },
        )

        for (code in listOf(401, 403, 500, 503)) {
            requestedPaths.clear()
            statusCode.set(code)
            val res = fallback.search(SearchQueryParams("mana"), 0)
            assertTrue(res is SearchRemoteResult.Failure)
            assertEquals(code, ((res as SearchRemoteResult.Failure).error as SearchError.Http).code)
            assertEquals(1, requestedPaths.size)
            assertEquals("/api/v2/bangumi", requestedPaths.single().substringBefore("?"))
        }

        requestedPaths.clear()
        statusCode.set(-1)
        val netRes = fallback.search(SearchQueryParams("mana"), 0)
        assertTrue(netRes is SearchRemoteResult.Failure)
        assertTrue((netRes as SearchRemoteResult.Failure).error is SearchError.Network)
        assertEquals(1, requestedPaths.size)
        assertEquals("/api/v2/bangumi", requestedPaths.single().substringBefore("?"))
    }

    @Test(timeout = 10_000)
    fun `host normalization isolates distinct ports and merges trailing slash differences`() = runBlocking {
        assertEquals("https://mana.example.com", SearchHostNormalizer.normalize("HTTPS://MANA.Example.COM/api/"))
        assertEquals("https://mana.example.com:8443", SearchHostNormalizer.normalize("https://mana.example.com:8443/"))
        assertEquals(null, SearchHostNormalizer.normalize(""))
        assertEquals(null, SearchHostNormalizer.normalize("/relative/path"))
        assertEquals(null, SearchHostNormalizer.normalize("ftp://example.com"))

        val pathsA = CopyOnWriteArrayList<String>()
        val pathsB = CopyOnWriteArrayList<String>()
        val (_, providerA) = startServer { path, out ->
            pathsA.add(path)
            if (path.startsWith("/api/v2/bangumi")) {
                out.writeJson(404, "{}")
            } else {
                out.writeJson(200, """{"total":0,"data":[]}""")
            }
        }
        val (_, providerB) = startServer { path, out ->
            pathsB.add(path)
            out.writeJson(200, """{"total":0,"data":[]}""")
        }

        var useA = true
        val switchingProvider = object : SearchApiEndpointProvider {
            override fun currentEndpoint(): SearchApiEndpoint =
                if (useA) providerA.currentEndpoint() else providerB.currentEndpoint()
        }
        val fallback = FallbackSearchRemoteDataSource(
            primary = MiraSearchRemoteDataSource(switchingProvider),
            endpointProvider = switchingProvider,
            telemetry = LogcatSearchTelemetry { _, _, _ -> },
        )

        fallback.search(SearchQueryParams("a"), 0)
        useA = false
        val resB = fallback.search(SearchQueryParams("b"), 0)

        assertTrue(resB is SearchRemoteResult.Success)
        assertFalse((resB as SearchRemoteResult.Success).usedLegacyFallback)
        assertEquals(1, pathsB.size)
        assertEquals("/api/v2/bangumi", pathsB.single().substringBefore("?"))
    }

    @Test(timeout = 10_000)
    fun `cancellation during primary search is propagated without falling back`() = runBlocking {
        val requestedPaths = CopyOnWriteArrayList<String>()
        val (_, provider) = startServer(readTimeoutMs = 5000L) { path, _ ->
            requestedPaths.add(path)
            Thread.sleep(3000L)
        }
        val fallback = FallbackSearchRemoteDataSource(
            primary = MiraSearchRemoteDataSource(provider),
            endpointProvider = provider,
            telemetry = LogcatSearchTelemetry { _, _, _ -> },
        )

        var cancelled = false
        val job = launch(Dispatchers.IO) {
            try {
                fallback.search(SearchQueryParams("mana"), 0)
                fail("Expected CancellationException")
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        delay(150L)
        job.cancel()
        job.join()

        assertTrue(cancelled)
        assertEquals(1, requestedPaths.size)
        assertEquals("/api/v2/bangumi", requestedPaths.single().substringBefore("?"))
    }

    @Test(timeout = 10_000)
    fun `cancellation during legacy fallback search is propagated`() = runBlocking {
        val (_, provider) = startServer(readTimeoutMs = 5000L) { path, out ->
            if (path.startsWith("/api/v2/bangumi")) {
                out.writeJson(404, "{}")
            } else {
                Thread.sleep(3000L)
            }
        }
        val fallback = FallbackSearchRemoteDataSource(
            primary = MiraSearchRemoteDataSource(provider),
            endpointProvider = provider,
            telemetry = LogcatSearchTelemetry { _, _, _ -> },
        )

        var cancelled = false
        val job = launch(Dispatchers.IO) {
            try {
                fallback.search(SearchQueryParams("mana"), 0)
                fail("Expected CancellationException")
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        delay(150L)
        job.cancel()
        job.join()

        assertTrue(cancelled)
    }

    private class LocalHttpServer(
        private val handler: (String, OutputStream) -> Unit,
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))

        @Volatile
        private var running = true

        val port: Int
            get() = serverSocket.localPort

        init {
            Thread {
                while (running) {
                    val socket = try {
                        serverSocket.accept()
                    } catch (_: Exception) {
                        break
                    }
                    Thread { handle(socket) }.apply {
                        isDaemon = true
                        start()
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
        }

        private fun handle(socket: Socket) {
            try {
                val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val line = reader.readLine() ?: return
                val path = line.split(" ").getOrElse(1) { "/" }
                while (true) {
                    val headerLine = reader.readLine() ?: break
                    if (headerLine.isEmpty()) break
                }
                val out = socket.getOutputStream()
                handler(path, out)
                out.flush()
            } catch (_: Exception) {
            } finally {
                runCatching { socket.close() }
            }
        }

        override fun close() {
            running = false
            runCatching { serverSocket.close() }
        }
    }

    private fun OutputStream.writeJson(status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(" OK\r\n")
            append("Connection: close\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n\r\n")
        }
        write(header.toByteArray(Charsets.ISO_8859_1))
        write(bytes)
        flush()
    }
}
