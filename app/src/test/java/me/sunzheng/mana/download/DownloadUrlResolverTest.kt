package me.sunzheng.mana.download

import me.sunzheng.mana.download.net.DownloadUrlResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-T2: `url` 优先, `downloadUrl` 兜底; 相对路径补全 host; 空/非法 host 防护.
 *
 * 采用 DA 审计意见 section 3-2 的结论: 下载默认源与播放器一致(`url` 优先),
 * `download_url` 字段语义未经确认, 仅作兜底.
 */
class DownloadUrlResolverTest {

    private val resolver = DownloadUrlResolver()
    private val host = "https://example.com"

    @Test
    fun `absolute url is used as is`() {
        val result = resolver.resolve(host, "https://cdn.example.com/media/1.mp4", null)
        assertTrue(result is DownloadUrlResolver.Result.Success)
        assertEquals(
            "https://cdn.example.com/media/1.mp4",
            (result as DownloadUrlResolver.Result.Success).url
        )
    }

    @Test
    fun `relative url is completed with configured host`() {
        val result = resolver.resolve(host, "/media/ep1.mp4", null)
        assertEquals(
            "https://example.com/media/ep1.mp4",
            (result as DownloadUrlResolver.Result.Success).url
        )
    }

    @Test
    fun `relative url without leading slash is completed safely`() {
        val result = resolver.resolve(host, "media/ep1.mp4", null)
        assertEquals(
            "https://example.com/media/ep1.mp4",
            (result as DownloadUrlResolver.Result.Success).url
        )
    }

    @Test
    fun `url wins over downloadUrl`() {
        val result = resolver.resolve(host, "/media/from-url.mp4", "https://cdn.example.com/other.mp4")
        assertEquals(
            "https://example.com/media/from-url.mp4",
            (result as DownloadUrlResolver.Result.Success).url
        )
    }

    @Test
    fun `downloadUrl is used as fallback when url is blank`() {
        val result = resolver.resolve(host, "   ", "https://cdn.example.com/other.mp4")
        assertEquals(
            "https://cdn.example.com/other.mp4",
            (result as DownloadUrlResolver.Result.Success).url
        )
    }

    @Test
    fun `missing source is reported`() {
        val result = resolver.resolve(host, null, " ")
        assertEquals(
            DownloadUrlResolver.REASON_NO_SOURCE,
            (result as DownloadUrlResolver.Result.Failure).reason
        )
    }

    @Test
    fun `blank host blocks relative url`() {
        val result = resolver.resolve("", "/media/ep1.mp4", null)
        assertEquals(
            DownloadUrlResolver.REASON_INVALID_HOST,
            (result as DownloadUrlResolver.Result.Failure).reason
        )
    }

    @Test
    fun `host without scheme is rejected`() {
        val result = resolver.resolve("example.com", "/media/ep1.mp4", null)
        assertEquals(
            DownloadUrlResolver.REASON_INVALID_HOST,
            (result as DownloadUrlResolver.Result.Failure).reason
        )
    }

    @Test
    fun `non http host is rejected`() {
        val result = resolver.resolve("ftp://example.com", "/media/ep1.mp4", null)
        assertEquals(
            DownloadUrlResolver.REASON_INVALID_HOST,
            (result as DownloadUrlResolver.Result.Failure).reason
        )
    }

    @Test
    fun `isValidHost accepts http and https and rejects blank or invalid hosts`() {
        assertTrue(resolver.isValidHost("https://example.com"))
        assertTrue(resolver.isValidHost("http://192.168.1.10:8080/"))
        assertTrue(!resolver.isValidHost(null))
        assertTrue(!resolver.isValidHost(""))
        assertTrue(!resolver.isValidHost("   "))
        assertTrue(!resolver.isValidHost("example.com"))
        assertTrue(!resolver.isValidHost("ftp://example.com"))
    }
}
