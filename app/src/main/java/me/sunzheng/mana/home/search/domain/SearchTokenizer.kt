package me.sunzheng.mana.home.search.domain

import java.text.Normalizer
import java.util.Locale

/**
 * 纯 Kotlin CJK Bi-gram 预分词器与确定性 64-bit 内容指纹计算器(架构设计 v2.1 §3.1.1 / §3.1.4).
 *
 * 严禁引入任何 Android / Compose / Room / Retrofit 依赖.
 */
object SearchTokenizer {

    /** 索引分词版本号; 升级分词策略时递增即可触发存量无损重算, 无需升 Room 版本. */
    const val CURRENT_INDEX_VERSION: Int = 1

    private const val FNV1A_64_OFFSET_BASIS: Long = -3750763034362895579L // 0xcbf29ce484222325
    private const val FNV1A_64_PRIME: Long = 1099511628211L // 0x100000001b3

    sealed interface FtsQueryPlan {
        /** 空白或纯标点查询, 无有效 FTS 检索词. */
        data object Empty : FtsQueryPlan

        /** 包含无法组成 2-gram 的单字 CJK 字符(如 "龙"), 需降级 LIKE 检索. */
        data object SingleCharFallback : FtsQueryPlan

        /** 可直接执行的 FTS4 MATCH 表达式与词元列表. */
        data class Match(
            val matchExpression: String,
            val tokens: List<String>,
        ) : FtsQueryPlan
    }

    /** NFKC + 去首尾空白 + ROOT 小写归一化. */
    fun normalize(raw: String): String {
        if (raw.isEmpty()) return ""
        return Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .trim()
            .lowercase(Locale.ROOT)
    }

    /**
     * 为建立 FTS4 倒排索引生成空格分隔的预分词文本.
     *
     * - 连续 CJK(汉字/平假名/片假名/韩文)切分为重叠 2-gram;
     * - 长度仅为 1 的孤立 CJK 字符保留单字词元, 兼容诸如 "A の B" 的局部词元命中;
     * - 连续字母/数字保留完整词元(如 "re0", "fate").
     */
    fun tokenizeForIndex(raw: String?): List<String> {
        if (raw.isNullOrEmpty()) return emptyList()
        val analysis = analyze(raw)
        if (analysis.indexTokens.isEmpty()) return emptyList()
        return analysis.indexTokens
    }

    fun indexText(raw: String?): String = tokenizeForIndex(raw).joinToString(separator = " ")

    /**
     * 构造 FTS4 查询计划:
     * - 若含任意长度=1 的 CJK 片段(如 "龙", "第1季"), 返回 [FtsQueryPlan.SingleCharFallback] 委托 LIKE;
     * - 否则对全部词元安全转义后拼装为 FTS4 MATCH 表达式.
     */
    fun buildQueryPlan(rawQuery: String): FtsQueryPlan {
        val analysis = analyze(rawQuery)
        if (analysis.hasSingleCharCjk) {
            return FtsQueryPlan.SingleCharFallback
        }
        if (analysis.queryTokens.isEmpty()) {
            return FtsQueryPlan.Empty
        }
        val expression = analysis.queryTokens.joinToString(separator = " ") { token ->
            formatQueryTerm(token)
        }
        return FtsQueryPlan.Match(
            matchExpression = expression,
            tokens = analysis.queryTokens.map { it.text },
        )
    }

    /**
     * 安全转义 FTS4 词元(包裹双引号并将内部双引号双写, 消除 `"`, `*`, `-`, `:` 等保留符注入风险).
     */
    fun escapeFtsToken(token: String): String {
        val escaped = token.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    /**
     * 计算确定性 64-bit FNV-1a 内容指纹(架构设计 v2.1 §3.1.4).
     */
    fun contentHash(
        indexVersion: Int,
        name: String?,
        nameCn: String?,
        summary: String?,
    ): Long {
        val payload = buildString {
            append(indexVersion)
            append('\u0000')
            append(name.orEmpty())
            append('\u0000')
            append(nameCn.orEmpty())
            append('\u0000')
            append(summary.orEmpty())
        }
        var hash = FNV1A_64_OFFSET_BASIS
        for (byte in payload.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toLong() and 0xFFL)
            hash *= FNV1A_64_PRIME
        }
        return hash
    }

    fun isCjkCodePoint(cp: Int): Boolean =
        cp in 0x4E00..0x9FFF || // CJK Unified Ideographs
            cp in 0x3400..0x4DBF || // CJK Extension A
            cp in 0xF900..0xFAFF || // CJK Compatibility Ideographs
            cp in 0x20000..0x2A6DF || // CJK Extension B
            cp in 0x2A700..0x2B73F || // CJK Extension C
            cp in 0x2B740..0x2B81F || // CJK Extension D
            cp in 0x2B820..0x2CEAF || // CJK Extension E
            cp in 0x2F800..0x2FA1F || // CJK Compatibility Supplement
            cp in 0x3040..0x309F || // Hiragana
            cp in 0x30A0..0x30FF || // Katakana (含长音符 ー U+30FC)
            cp in 0x31F0..0x31FF || // Katakana Phonetic Extensions
            cp in 0xAC00..0xD7AF || // Hangul Syllables
            cp in 0x1100..0x11FF || // Hangul Jamo
            cp in 0x3130..0x318F // Hangul Compatibility Jamo

    private fun formatQueryTerm(token: QueryToken): String {
        val value = token.text
        if (!token.isCjkBigram && value.length >= 2 && isPureAsciiAlphaNumeric(value)) {
            return "$value*"
        }
        return escapeFtsToken(value)
    }

    private fun isPureAsciiAlphaNumeric(value: String): Boolean {
        for (ch in value) {
            val valid = (ch in 'a'..'z') || (ch in '0'..'9')
            if (!valid) return false
        }
        return value.isNotEmpty()
    }

    private fun analyze(raw: String): TokenAnalysis {
        val normalized = normalize(raw)
        if (normalized.isEmpty()) {
            return TokenAnalysis(
                indexTokens = emptyList(),
                queryTokens = emptyList(),
                hasSingleCharCjk = false,
            )
        }

        val indexTokens = ArrayList<String>()
        val queryTokens = ArrayList<QueryToken>()
        val cjkRun = ArrayList<String>()
        val wordRun = StringBuilder()
        var hasSingleCharCjk = false

        fun flushCjkRun() {
            if (cjkRun.isEmpty()) return
            if (cjkRun.size == 1) {
                hasSingleCharCjk = true
                indexTokens.add(cjkRun[0])
            } else {
                for (i in 0 until cjkRun.size - 1) {
                    val bigram = cjkRun[i] + cjkRun[i + 1]
                    indexTokens.add(bigram)
                    queryTokens.add(QueryToken(text = bigram, isCjkBigram = true))
                }
            }
            cjkRun.clear()
        }

        fun flushWordRun() {
            if (wordRun.isEmpty()) return
            val word = wordRun.toString()
            indexTokens.add(word)
            queryTokens.add(QueryToken(text = word, isCjkBigram = false))
            wordRun.setLength(0)
        }

        var i = 0
        while (i < normalized.length) {
            val cp = normalized.codePointAt(i)
            val count = Character.charCount(cp)
            when {
                isCjkCodePoint(cp) -> {
                    flushWordRun()
                    cjkRun.add(normalized.substring(i, i + count))
                }
                Character.isLetterOrDigit(cp) -> {
                    flushCjkRun()
                    wordRun.appendCodePoint(cp)
                }
                else -> {
                    flushCjkRun()
                    flushWordRun()
                }
            }
            i += count
        }
        flushCjkRun()
        flushWordRun()

        return TokenAnalysis(
            indexTokens = indexTokens,
            queryTokens = queryTokens.distinct(),
            hasSingleCharCjk = hasSingleCharCjk,
        )
    }

    private data class QueryToken(
        val text: String,
        val isCjkBigram: Boolean,
    )

    private data class TokenAnalysis(
        val indexTokens: List<String>,
        val queryTokens: List<QueryToken>,
        val hasSingleCharCjk: Boolean,
    )
}
