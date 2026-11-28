package me.sunzheng.mana.download.storage

import java.io.IOException
import java.util.Locale

/**
 * 存储空间不足领域异常(架构设计文档 section 3.3.3).
 */
class InsufficientStorageException(
    val requiredBytes: Long,
    val availableBytes: Long
) : IOException("insufficient storage: required=$requiredBytes available=$availableBytes")

/**
 * 下载或续传期间底层文件/文档遭第三方删除或篡改异常.
 */
class ExternalFileTamperedException(
    val deleted: Boolean
) : IOException(if (deleted) "file deleted externally" else "file modified externally")

/**
 * 存储权限缺失/被撤回或外置目录不可用异常.
 */
class StoragePermissionOrUnavailableException(
    val reason: StorageIssueReason
) : IOException("storage unavailable: $reason")

/**
 * 纯 Kotlin 下载存储空间水位核算策略(架构设计文档 section 3.3.3).
 *
 * 严禁引入 `android.*` 依赖.
 */
object DownloadSpacePolicy {

    /** 无法获取底层可用空间时的统一哨兵值(放行交由写盘 ENOSPC 兜底). */
    const val UNKNOWN_AVAILABLE_BYTES = -1L

    /** 系统与 SQLite 安全保留水位: 32 MB. */
    const val SAFETY_RESERVE_BYTES = 32L * 1024L * 1024L

    /** 总长度未知时的预检最小可用空间门槛: 48 MB. */
    const val MIN_PREFLIGHT_FREE_BYTES = 48L * 1024L * 1024L

    /** 未知长度流写盘期间每累计写入 4 MB 复检一次可用空间. */
    const val STREAM_SPACE_CHECK_BYTES = 4L * 1024L * 1024L

    /**
     * 计算预检所需最小可用字节数(支持跨存储根 .part 迁入字节核算).
     */
    fun computeRequiredPreflightBytes(
        knownRemainingBytes: Long,
        activePeersRemainingBytes: Long,
        migrationBytes: Long = 0L
    ): Long {
        val peers = activePeersRemainingBytes.coerceAtLeast(0L)
        val migration = migrationBytes.coerceAtLeast(0L)
        return if (knownRemainingBytes > 0L) {
            migration + knownRemainingBytes + peers + SAFETY_RESERVE_BYTES
        } else {
            migration + peers + MIN_PREFLIGHT_FREE_BYTES
        }
    }

    /**
     * 预检可用空间; 当 [availableBytes] 小于 0 (容量未知)时放行交由写盘 ENOSPC 兜底.
     */
    fun checkPreflight(
        availableBytes: Long,
        knownRemainingBytes: Long,
        activePeersRemainingBytes: Long,
        migrationBytes: Long = 0L
    ) {
        if (availableBytes < 0L) {
            return
        }
        val required = computeRequiredPreflightBytes(
            knownRemainingBytes = knownRemainingBytes,
            activePeersRemainingBytes = activePeersRemainingBytes,
            migrationBytes = migrationBytes
        )
        if (availableBytes < required) {
            throw InsufficientStorageException(
                requiredBytes = required,
                availableBytes = availableBytes
            )
        }
    }

    /**
     * 未知长度流式写盘期间的低水位复检.
     */
    fun checkMidStream(availableBytes: Long) {
        if (availableBytes in 0L until SAFETY_RESERVE_BYTES) {
            throw InsufficientStorageException(
                requiredBytes = SAFETY_RESERVE_BYTES,
                availableBytes = availableBytes
            )
        }
    }
}

/**
 * 满盘异常链分类器: 沿 cause 链识别 [InsufficientStorageException], POSIX ENOSPC(28),
 * 满盘错误文案及低水位下的 IOException(纯 Kotlin, 零 `android.*` import).
 */
object InsufficientStorageClassifier {

    const val POSIX_ENOSPC = 28
    private const val MAX_CAUSE_DEPTH = 10

    private val LOW_SPACE_KEYWORDS = listOf(
        "enospc",
        "no space left on device",
        "disk is full",
        "not enough space"
    )

    fun isInsufficientStorage(
        error: Throwable,
        latestAvailableBytes: Long = DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
    ): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is InsufficientStorageException) {
                return true
            }
            if (isEnospcErrnoException(current)) {
                return true
            }
            val message = current.message?.lowercase(Locale.ROOT)
            if (message != null && LOW_SPACE_KEYWORDS.any { keyword -> message.contains(keyword) }) {
                return true
            }
            val next = current.cause
            if (next === current) {
                break
            }
            current = next
            depth++
        }
        return error is IOException &&
            latestAvailableBytes in 0L until DownloadSpacePolicy.SAFETY_RESERVE_BYTES
    }

    private fun isEnospcErrnoException(throwable: Throwable): Boolean {
        val clazz = throwable.javaClass
        if (clazz.name != "android.system.ErrnoException" && clazz.simpleName != "ErrnoException") {
            return false
        }
        return runCatching {
            var type: Class<*>? = clazz
            while (type != null) {
                val field = runCatching { type.getDeclaredField("errno") }.getOrNull()
                if (field != null) {
                    field.isAccessible = true
                    val value = field.get(throwable)
                    return@runCatching value is Int && value == POSIX_ENOSPC
                }
                type = type.superclass
            }
            false
        }.getOrDefault(false)
    }
}
