package me.sunzheng.mana.ui.image

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 纯 JVM 单测：ImageKit url 改写（命中 / 不命中 / 空值）。
 *
 * 改写语义必须与 `HostUtil.imagekitSupport` 一致：只对 `https://ik.imagekit.io` 生效、
 * 尺寸向上取整到 20 的倍数、已有 `tr` 参数时保持原样。
 */
class ImageKitRewriteTest {

    private val cover = "https://ik.imagekit.io/acct/path/cover.jpg"

    @Test
    fun `imagekit url gets explicit target size`() {
        assertEquals("$cover?tr=w-280,h-380", rewriteImageKitUrl(cover, 288, 384))
    }

    @Test
    fun `non imagekit url is returned unchanged`() {
        val other = "https://cdn.example.com/a.jpg"
        assertEquals(other, rewriteImageKitUrl(other, 288, 384))
    }

    @Test
    fun `empty url is returned unchanged`() {
        assertEquals("", rewriteImageKitUrl("", 288, 384))
    }

    @Test
    fun `undefined target size leaves url unchanged`() {
        assertEquals(cover, rewriteImageKitUrl(cover, 0, 0))
    }

    @Test
    fun `existing transformation wins`() {
        val transformed = "$cover?tr=w-100"
        assertEquals(transformed, rewriteImageKitUrl(transformed, 288, 384))
    }

    @Test
    fun `existing query string is extended with ampersand`() {
        assertEquals(
            "$cover?updatedAt=123&tr=w-280,h-380",
            rewriteImageKitUrl("$cover?updatedAt=123", 288, 384),
        )
    }

    @Test
    fun `width only is enough to rewrite`() {
        assertEquals("$cover?tr=w-300", rewriteImageKitUrl(cover, 300, 0))
    }
}
