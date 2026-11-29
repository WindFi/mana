package me.sunzheng.mana.download.net

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 下载源 URL 安全解析(架构设计文档 section 5.2 / T2, 采用 DA 审计意见 section 3-2 的结论).
 *
 * 选源优先级: `videoFile.url` 优先, `downloadUrl` 仅兜底.
 *
 * 理由: 现有播放链路(`VideoFileEntity.parseExtractorMediaSource`)只使用 `url` + 用户配置的
 * host 拼接; `download_url` 在全仓除数据模型外没有使用点, 语义未经后端确认, 若它是绝对地址
 * 可能绕过用户自建 host / 鉴权 / 节点路由. 先走 `url` 与播放器一致, `downloadUrl` 仅在
 * `url` 为空时兜底.
 */
@Singleton
class DownloadUrlResolver @Inject constructor() {

    sealed class Result {
        data class Success(val url: String) : Result()
        data class Failure(val reason: String) : Result()
    }

    companion object {
        const val REASON_NO_SOURCE = "no_source"
        const val REASON_INVALID_HOST = "invalid_host"
        const val REASON_INVALID_URL = "invalid_url"
    }

    /**
     * @param host 用户在设置里配置的服务器地址(可为空串).
     * @param url  `VideoFileEntity.url`(相对或绝对路径).
     * @param downloadUrl `VideoFileEntity.downloadUrl`, 仅在 `url` 为空时兜底.
     */
    fun resolve(host: String?, url: String?, downloadUrl: String?): Result {
        val raw = url?.trim().takeIf { !it.isNullOrBlank() }
            ?: downloadUrl?.trim().takeIf { !it.isNullOrBlank() }
            ?: return Result.Failure(REASON_NO_SOURCE)

        // 1) 已经是可用的绝对地址: 直接使用(不拼接用户 host).
        parseAbsolute(raw)?.let { return Result.Success(it) }

        // 2) 相对路径: 先校验 host, 再补全.
        val normalizedHost = normalizeHost(host)
            ?: return Result.Failure(REASON_INVALID_HOST)
        val joined = buildString {
            append(normalizedHost)
            if (!raw.startsWith("/")) append('/')
            append(raw)
        }
        val parsed = joined.toHttpUrlOrNull()
            ?: return Result.Failure(REASON_INVALID_URL)
        return Result.Success(parsed.toString())
    }

    /** 校验服务器 Host 是否为合法的 http/https 地址(供无缓存剧集拉取前前置校验). */
    fun isValidHost(host: String?): Boolean = normalizeHost(host) != null

    private fun parseAbsolute(raw: String): String? {
        val lower = raw.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val parsed = raw.toHttpUrlOrNull() ?: return null
        return if (parsed.host.isBlank()) null else parsed.toString()
    }

    private fun normalizeHost(host: String?): String? {
        val trimmed = host?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (parsed.host.isBlank()) return null
        return trimmed.trimEnd('/')
    }
}
