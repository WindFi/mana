package me.sunzheng.mana.home.search.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.sunzheng.mana.home.search.data.remote.BangumiSearchApi
import me.sunzheng.mana.home.search.data.remote.InvalidHostException
import me.sunzheng.mana.home.search.data.remote.MiraSearchRemoteDataSource
import me.sunzheng.mana.home.search.data.remote.SearchApiEndpoint
import me.sunzheng.mana.home.search.data.remote.SearchApiEndpointProvider
import me.sunzheng.mana.home.search.data.remote.SearchHostNormalizer
import me.sunzheng.mana.home.search.domain.SearchError
import me.sunzheng.mana.home.search.domain.SearchItemType
import me.sunzheng.mana.home.search.domain.SearchOrderBy
import me.sunzheng.mana.home.search.domain.SearchQueryParams
import me.sunzheng.mana.home.search.domain.SearchRemoteResult
import me.sunzheng.mana.home.search.domain.SearchSortOrder
import me.sunzheng.mana.home.search.domain.SearchSubTypes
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MiraSearchRemoteDataSourceTest {

    private var server: LocalHttpServer? = null

    @After
    fun tearDown() {
        server?.close()
    }

    private fun startServer(
        readTimeoutMs: Long = 2000L,
        handler: (String, OutputStream) -> Unit,
    ): SearchApiEndpointProvider {
        val srv = LocalHttpServer(handler)
        server = srv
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
        return object : SearchApiEndpointProvider {
            override fun currentEndpoint(): SearchApiEndpoint =
                SearchApiEndpoint(normalizedHost = normalized, api = api)
        }
    }

    @Test(timeout = 10_000)
    fun `search encodes api bangumi path default limit 15 airDate desc and parses response`() = runBlocking {
        val capturedRequestPath = AtomicReference<String>()
        val id = UUID.randomUUID().toString()
        val bodyJson = """
            {
              "total": 42,
              "data": [
                {
                  "id": "$id",
                  "bgmId": 400602,
                  "name": "Sousou no Frieren",
                  "nameCn": "葬送的芙莉莲",
                  "summary": "旅途开始",
                  "coverImage": {
                    "id": "${UUID.randomUUID()}",
                    "width": 400,
                    "height": 600,
                    "dominantColor": "#123456",
                    "url": "https://cdn.example.com/frieren.jpg"
                  },
                  "airDate": "2023-09-29",
                  "airWeekday": 5,
                  "type": "anime",
                  "subType": "TV",
                  "itemId": null
                }
              ]
            }
        """.trimIndent()

        val provider = startServer { path, out ->
            capturedRequestPath.set(path)
            out.writeJson(200, bodyJson)
        }
        val dataSource = MiraSearchRemoteDataSource(provider)

        val result = dataSource.search(
            params = SearchQueryParams(keyword = "frieren"),
            offset = 0,
        )

        assertTrue(result is SearchRemoteResult.Success)
        val success = result as SearchRemoteResult.Success
        assertEquals(42, success.total)
        assertEquals(1, success.rawCount)
        assertFalse(success.usedLegacyFallback)
        assertEquals(UUID.fromString(id), success.items.single().id)

        val path = capturedRequestPath.get()
        assertTrue(path.startsWith("/api/v2/bangumi?"))
        assertTrue(path.contains("keyword=frieren"))
        assertTrue(path.contains("offset=0"))
        assertTrue(path.contains("limit=15"))
        assertTrue(path.contains("orderBy=airDate"))
        assertTrue(path.contains("sort=desc"))
    }

    @Test(timeout = 10_000)
    fun `search encodes all 8 query parameters when filters are provided`() = runBlocking {
        val capturedRequestPath = AtomicReference<String>()
        val provider = startServer { path, out ->
            capturedRequestPath.set(path)
            out.writeJson(200, """{"total":0,"data":[]}""")
        }
        val dataSource = MiraSearchRemoteDataSource(provider)

        dataSource.search(
            params = SearchQueryParams(
                keyword = "eva",
                type = SearchItemType.ANIME,
                subType = SearchSubTypes.MOVIE,
                eps = 1,
                limit = 15,
                orderBy = SearchOrderBy.AIR_DATE,
                sort = SearchSortOrder.ASC,
            ),
            offset = 30,
        )

        val path = capturedRequestPath.get()
        assertTrue(path.startsWith("/api/v2/bangumi?"))
        assertTrue(path.contains("keyword=eva"))
        assertTrue(path.contains("offset=30"))
        assertTrue(path.contains("limit=15"))
        assertTrue(path.contains("type=Anime"))
        assertTrue(path.contains("subType=Movie"))
        assertTrue(path.contains("eps=1"))
        assertTrue(path.contains("orderBy=airDate"))
        assertTrue(path.contains("sort=asc"))
    }

    @Test(timeout = 10_000)
    fun `http error status returns SearchError Http`() = runBlocking {
        val provider = startServer { _, out ->
            out.writeJson(500, """{"error":"boom"}""")
        }
        val result = MiraSearchRemoteDataSource(provider).search(SearchQueryParams("mana"), 0)

        assertTrue(result is SearchRemoteResult.Failure)
        val error = (result as SearchRemoteResult.Failure).error
        assertTrue(error is SearchError.Http)
        assertEquals(500, (error as SearchError.Http).code)
    }

    @Test(timeout = 10_000)
    fun `network timeout returns SearchError Network`() = runBlocking {
        val provider = startServer(readTimeoutMs = 200L) { _, _ ->
            Thread.sleep(800L)
        }
        val result = MiraSearchRemoteDataSource(provider).search(SearchQueryParams("mana"), 0)

        assertTrue(result is SearchRemoteResult.Failure)
        assertTrue((result as SearchRemoteResult.Failure).error is SearchError.Network)
    }

    @Test
    fun `invalid host returns SearchError InvalidHost`() = runBlocking {
        val badProvider = object : SearchApiEndpointProvider {
            override fun currentEndpoint(): SearchApiEndpoint {
                throw InvalidHostException("bad host")
            }
        }
        val result = MiraSearchRemoteDataSource(badProvider).search(SearchQueryParams("mana"), 0)

        assertTrue(result is SearchRemoteResult.Failure)
        assertTrue((result as SearchRemoteResult.Failure).error is SearchError.InvalidHost)
    }

    @Test(timeout = 10_000)
    fun `cancellation exception is propagated without being swallowed`() = runBlocking {
        val provider = startServer(readTimeoutMs = 5000L) { _, _ ->
            Thread.sleep(3000L)
        }
        val dataSource = MiraSearchRemoteDataSource(provider)

        var caughtCancellation = false
        val job = launch(Dispatchers.IO) {
            try {
                dataSource.search(SearchQueryParams("mana"), 0)
                fail("Expected CancellationException")
            } catch (e: CancellationException) {
                caughtCancellation = true
                throw e
            }
        }
        delay(100L)
        job.cancel()
        job.join()

        assertTrue(caughtCancellation)
    }

    @Test(timeout = 10_000)
    fun `search preserves items missing id via fallback id instead of dropping page`() = runBlocking {
        val bodyJson = """
            {
              "total": 1,
              "data": [
                {
                  "bgmId": 400602,
                  "name": "Sousou no Frieren",
                  "nameCn": "葬送的芙莉莲",
                  "summary": "没有返回顶层 id",
                  "airDate": "2023-09-29",
                  "airWeekday": 5,
                  "type": "anime"
                }
              ]
            }
        """.trimIndent()
        val provider = startServer { _, out ->
            out.writeJson(200, bodyJson)
        }

        val result = MiraSearchRemoteDataSource(provider).search(SearchQueryParams("frieren"), 0)

        assertTrue(result is SearchRemoteResult.Success)
        val success = result as SearchRemoteResult.Success
        assertEquals(1, success.items.size)
        assertEquals("葬送的芙莉莲", success.items.single().nameCn)
    }

    @Test(timeout = 10_000)
    fun `search endpoint path is locked to v2 bangumi to prevent regression`() = runBlocking {
        assertEquals("/api/v2/bangumi", BangumiSearchApi.PATH_SEARCH_V2)

        val capturedRequestPath = AtomicReference<String>()
        val provider = startServer { path, out ->
            capturedRequestPath.set(path)
            out.writeJson(200, """{"total":0,"data":[]}""")
        }

        val result = MiraSearchRemoteDataSource(provider).search(SearchQueryParams("mana"), 0)

        assertTrue(result is SearchRemoteResult.Success)
        val requestPath = capturedRequestPath.get().substringBefore("?")
        assertEquals("/api/v2/bangumi", requestPath)
        assertFalse(requestPath.equals("/api/bangumi", ignoreCase = true))
        assertFalse(requestPath.equals("/api/home/bangumi", ignoreCase = true))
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
