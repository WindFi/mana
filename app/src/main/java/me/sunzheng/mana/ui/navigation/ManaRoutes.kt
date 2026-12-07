package me.sunzheng.mana.ui.navigation

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 路由常量与参数编解码的唯一出处（架构 7.1 / 4.4）。
 *
 * 本对象只持有字符串与纯函数，**不持有任何 Composable**；页面注册与共享元素作用域归 `ManaNavHost`。
 * `player` 与 `downloads` 不是路由，终态仍是独立 Activity 宿主。
 */
object ManaRoutes {

    // 一级栏
    const val HOME = "home"
    const val FAVORITES = "favorites"
    const val PROFILE = "profile"

    // 二级页
    const val FEEDBACK = "feedback"

    // 门控
    const val LOGIN = "login"
    const val HOST = "host"

    // 参数名
    const val ARG_BANGUMI_ID = "bangumiId"
    const val ARG_QUERY = "q"

    // 路由模板
    const val DETAIL = "detail/{$ARG_BANGUMI_ID}"
    const val SEARCH = "search?$ARG_QUERY={$ARG_QUERY}"

    private const val SHARED_ELEMENT_COVER_PREFIX = "bangumi-cover-"

    /** 详情页路由；[bangumiId] 会做 url 转义，避免 `/`、`?` 等字符破坏路由匹配。 */
    @JvmStatic
    fun detailRoute(bangumiId: String): String = "detail/${encodeArgument(bangumiId)}"

    /** 搜索页路由；[query] 为空时落到无参 `search`（`q` 在 NavHost 里声明为可空）。 */
    @JvmStatic
    fun searchRoute(query: String? = null): String =
        if (query.isNullOrEmpty()) {
            "search"
        } else {
            "search?$ARG_QUERY=${encodeArgument(query)}"
        }

    /**
     * 首页 / 收藏 / 搜索三条入口共用的共享元素 key，统一为 `bangumi-cover-{id}`。
     * 用未转义的原始 id，保证不同页面传入同一个 id 时 key 完全一致。
     */
    @JvmStatic
    fun sharedElementCoverKey(bangumiId: String): String =
        SHARED_ELEMENT_COVER_PREFIX + bangumiId

    /**
     * 把参数值转成可安全放进路由的字符串。
     *
     * 空格编码为 `%20`（不用 `+`），与 Android Navigation 的 `Uri.decode` 语义一致。
     */
    @JvmStatic
    fun encodeArgument(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    /**
     * 与 [encodeArgument] 互逆的解码。
     *
     * 注意：Navigation 在匹配路由时已经对参数做过一次 `Uri.decode`，页面若直接从
     * `NavBackStackEntry.arguments` 取值则**不需要**再调用本函数；本函数用于手动解析原始路由串
     * （以及需要与 [encodeArgument] 成对做编解码校验的场景）。
     */
    @JvmStatic
    fun decodeArgument(value: String): String =
        URLDecoder.decode(value, Charsets.UTF_8.name())
}
