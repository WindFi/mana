package me.sunzheng.mana.utils

import kotlin.math.roundToInt

object HostUtil {

    const val IMAGEKIT = "https://ik.imagekit.io"

    /**
     * 绝对 url（带 scheme 与 authority，例如 `https://ik.imagekit.io/a.jpg`）直接返回；
     * 相对路径则拼上 [host]。
     *
     * Q6：旧实现里的 `host!!` / `url!!` 会在空值上抛 NPE，这里改为空安全并保持既有语义：
     * 空 url 只返回规范化后的 host，空 host 不抛异常。
     */
    @JvmStatic
    fun makeUp(host: String? = null, url: String? = null): String {
        val safeUrl = url.orEmpty()
        val safeHost = host?.let {
            if (it.endsWith("/")) it.substring(0, it.length - 1) else it
        }.orEmpty()
        if (safeUrl.isEmpty()) return safeHost
        return if (ABSOLUTE_URL_WITH_AUTHORITY.containsMatchIn(safeUrl)) {
            safeUrl
        } else {
            safeHost + safeUrl
        }
    }

    /**
     * 与 Android `Uri.parse(url).host` 判定等价的纯 JVM 实现：以 `//authority` 开头（可带 scheme）即视为绝对 url。
     *
     * 用纯 Kotlin 实现是为了让 `makeUp` 的空值行为可以在 JVM 单测里直接验证（原实现依赖 framework）。
     * 旧实现末尾的 `toUri().toString()` 对 `Uri.parse` 的原字符串是恒等变换，因此这里直接拼接不改变结果。
     */
    private val ABSOLUTE_URL_WITH_AUTHORITY =
        Regex("^(?:[a-zA-Z][a-zA-Z0-9+.\\-]*:)?//[^/?#\\s]+")

    /**
     * Appends an ImageKit transformation (`tr=w-..,h-..`) to [url] when it is hosted on ImageKit.
     *
     * The returned url is used as the image loader model, so it also becomes the cache key: the same
     * asset requested at two different sizes is cached (and transformed by ImageKit) separately.
     *
     * @param width  target width in px, <= 0 when unknown.
     * @param height target height in px, <= 0 when unknown.
     * @param ratio  target height / width, <= 0 when unknown. Only used to derive the missing
     *               dimension when exactly one of [width] / [height] is known.
     * @return the transformed url, or [url] unchanged when it is not an ImageKit url or when no
     *         dimension can be derived.
     */
    @JvmStatic
    fun imagekitSupport(
        url: String,
        width: Float = -1f,
        height: Float = -1f,
        ratio: Float = -1f
    ): String {
        if (!url.startsWith(IMAGEKIT)) return url

        val widthPx = dimension(width)
        val heightPx = dimension(height)
        val endFix: String? = when {
            widthPx != null && heightPx != null -> "w-$widthPx,h-$heightPx"
            widthPx != null -> "w-$widthPx" + (dimension(width * ratio)?.let { ",h-$it" } ?: "")
            heightPx != null -> "h-$heightPx" + (dimension(height / ratio)?.let { ",w-$it" } ?: "")
            else -> null
        } ?: return url

        // Respect an explicit transformation already present in the url.
        if (url.hasTransformParam()) return url

        val separator = when {
            url.endsWith("?") || url.endsWith("&") -> ""
            url.contains('?') -> "&"
            else -> "?"
        }
        return "$url${separator}tr=$endFix"
    }

    /**
     * Rounds a positive dimension to the nearest multiple of 20 so ImageKit can reuse its own
     * cache across slightly different view sizes.
     *
     * @return the rounded value, or null when [value] is not usable.
     */
    private fun dimension(value: Float): Int? {
        if (value <= 0f || !value.isFinite()) return null
        val rounded = (value / 20f).roundToInt() * 20
        return if (rounded > 0) rounded else null
    }

    /** Returns true when the query string already declares a `tr` parameter. */
    private fun String.hasTransformParam(): Boolean =
        substringAfter('?', "").split('&').any { it.substringBefore('=') == "tr" }
}