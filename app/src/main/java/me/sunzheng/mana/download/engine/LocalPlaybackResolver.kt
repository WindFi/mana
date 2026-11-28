package me.sunzheng.mana.download.engine

import android.content.ContentResolver
import android.net.Uri
import androidx.annotation.WorkerThread
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.download.storage.CompletedFileVerification
import me.sunzheng.mana.download.storage.FileIntegrityPolicy
import me.sunzheng.mana.download.storage.FileSnapshot
import java.io.File
import java.net.URI
import java.util.UUID

/**
 * VideoPlayer 双协议(`file://` + `content://`)本地优先解析器与会话回退协调器
 * (架构设计文档 section 3.3.5 / T6).
 *
 * 线程安全契约:
 * - [resolveLocalPlayback], [resolveLocalUri], [resolveLocalFile] 执行阻塞式 Room 查询与
 *   本地文件 / SAF DocumentsContract 校验, 调用方必须通过 `@Named("downloadIo")` 在后台线程调用;
 * - [fallbackEpisodeIds] 使用同步集合保护并发读写.
 *
 * 失效与权限不可达分流:
 * - [CompletedFileVerification.DeletedExternally] / [CompletedFileVerification.ModifiedExternally]:
 *   回调 [onInvalidated] 触发异步归位 `FAILED`, 同时加入本会话回退黑名单并返回 null;
 * - [CompletedFileVerification.StorageUnavailable]:
 *   仅加入本会话回退黑名单返回 null(回退在线播放), 严禁调用 [onInvalidated] 毁坏 Room `COMPLETED` 记录.
 */
class LocalPlaybackResolver(
    private val taskLookup: (UUID) -> DownloadTaskEntity?,
    private val verifier: (DownloadTaskEntity) -> CompletedFileVerification = defaultFileVerifier(),
    private val uriResolver: (DownloadTaskEntity) -> Uri? = defaultUriResolver(),
    private val onInvalidated: (episodeId: UUID, verification: CompletedFileVerification) -> Unit = { _, _ -> }
) {

    // 解析在后台 downloadIo 线程执行, markFallback 在主线程播放器错误回调执行, 用同步集合防竞态.
    private val fallbackEpisodeIds: MutableSet<UUID> =
        java.util.Collections.synchronizedSet(mutableSetOf())

    data class ResolvedLocalPlayback(
        val uri: Uri,
        val task: DownloadTaskEntity
    )

    /**
     * 纯 JVM 单测可验证的归一化目标描述(Android 运行时由 [resolveLocalPlayback] 封装为 [Uri]).
     */
    internal data class ResolvedLocalTarget(
        val uriString: String,
        val scheme: String?,
        val task: DownloadTaskEntity
    )

    /**
     * 单次查询返回本地可播放 [Uri](兼容 `file://` 与 `content://`)与下载任务元信息.
     *
     * @param selectedVideoFileId 用户在播放器里手动切换的片源; 与下载记录不一致时
     *        不命中本地文件且不污染回退黑名单(允许用户在多源场景下切到其他在线源).
     */
    @WorkerThread
    fun resolveLocalPlayback(
        episodeId: UUID,
        selectedVideoFileId: UUID? = null
    ): ResolvedLocalPlayback? {
        val task = resolveVerifiedTask(episodeId, selectedVideoFileId) ?: return null
        val uri = uriResolver(task)
        if (uri == null) {
            markFallback(episodeId)
            return null
        }
        return ResolvedLocalPlayback(uri = uri, task = task)
    }

    /**
     * @param selectedVideoFileId 用户在播放器里手动切换的片源; 与下载记录不一致时
     *        不命中本地文件.
     */
    @WorkerThread
    fun resolveLocalUri(
        episodeId: UUID,
        selectedVideoFileId: UUID? = null
    ): Uri? = resolveLocalPlayback(episodeId, selectedVideoFileId)?.uri

    /**
     * 兼容旧版基于 [File] 的调用方: 当解析结果为 `file://` 时返回对应 [File],
     * 为 `content://` 时返回 null(且不标记回退黑名单).
     */
    @WorkerThread
    fun resolveLocalFile(
        episodeId: UUID,
        selectedVideoFileId: UUID? = null
    ): File? {
        val task = resolveVerifiedTask(episodeId, selectedVideoFileId) ?: return null
        val uriResult = runCatching { uriResolver(task) }
        if (uriResult.isSuccess) {
            val uri = uriResult.getOrNull()
            if (uri == null) {
                markFallback(episodeId)
                return null
            }
            return if (uri.scheme == ContentResolver.SCHEME_FILE) {
                uri.path?.takeIf { it.isNotBlank() }?.let { File(it) }
            } else {
                null
            }
        }
        val error = uriResult.exceptionOrNull()
        if (!isUnmockedAndroidUriError(error)) {
            throw error ?: IllegalStateException("uriResolver failed")
        }
        val location = resolveLocationString(task)
        if (location == null) {
            markFallback(episodeId)
            return null
        }
        return if (extractScheme(location) == ContentResolver.SCHEME_FILE) {
            toFileFromLocation(task.localFilePath)
        } else {
            null
        }
    }

    @WorkerThread
    internal fun resolveLocalTarget(
        episodeId: UUID,
        selectedVideoFileId: UUID? = null
    ): ResolvedLocalTarget? {
        val task = resolveVerifiedTask(episodeId, selectedVideoFileId) ?: return null
        val location = resolveLocationString(task)
        if (location == null) {
            markFallback(episodeId)
            return null
        }
        return ResolvedLocalTarget(
            uriString = location,
            scheme = extractScheme(location),
            task = task
        )
    }

    fun markFallback(episodeId: UUID) {
        fallbackEpisodeIds.add(episodeId)
    }

    fun isFallback(episodeId: UUID): Boolean = episodeId in fallbackEpisodeIds

    fun resetFallback(episodeId: UUID) {
        fallbackEpisodeIds.remove(episodeId)
    }

    private fun resolveVerifiedTask(
        episodeId: UUID,
        selectedVideoFileId: UUID?
    ): DownloadTaskEntity? {
        if (episodeId in fallbackEpisodeIds) return null
        val task = taskLookup(episodeId) ?: return null
        if (task.downloadStatus != DownloadStatus.COMPLETED) return null

        if (selectedVideoFileId != null &&
            task.videoFileId != null &&
            selectedVideoFileId != task.videoFileId
        ) {
            return null
        }

        return when (val verification = verifier(task)) {
            is CompletedFileVerification.Valid -> task
            CompletedFileVerification.DeletedExternally,
            CompletedFileVerification.ModifiedExternally -> {
                onInvalidated(episodeId, verification)
                markFallback(episodeId)
                null
            }

            is CompletedFileVerification.StorageUnavailable -> {
                // 存储未授权或外置介质卸载: 仅本会话回退在线, 严禁触发 onInvalidated 破坏记录.
                markFallback(episodeId)
                null
            }
        }
    }

    companion object {
        private const val FILE_SCHEME_PREFIX = "${ContentResolver.SCHEME_FILE}://"
        private const val CONTENT_SCHEME_PREFIX = "${ContentResolver.SCHEME_CONTENT}://"

        /** 本地文件必须真实存在, 可读且长度大于 0, 否则视为 "本地失效". */
        fun isPlayableLocalFile(file: File): Boolean =
            file.exists() && file.isFile && file.canRead() && file.length() > 0L

        /** 判断播放 Uri 协议是否属于本地离线播放(`file://` 或 `content://`). */
        fun isLocalPlaybackScheme(scheme: String?): Boolean =
            scheme == ContentResolver.SCHEME_FILE || scheme == ContentResolver.SCHEME_CONTENT

        fun defaultFileVerifier(): (DownloadTaskEntity) -> CompletedFileVerification = { task ->
            val file = toFileFromLocation(task.localFilePath)
            if (file == null) {
                CompletedFileVerification.DeletedExternally
            } else {
                val snapshot = if (file.exists() && file.isFile) {
                    FileSnapshot(
                        exists = true,
                        canRead = file.canRead(),
                        length = file.length(),
                        lastModified = file.lastModified()
                    )
                } else {
                    FileSnapshot.MISSING
                }
                FileIntegrityPolicy.verifyCompleted(
                    snapshot = snapshot,
                    expectedTotalBytes = task.totalBytes,
                    recordedLastModified = task.fileLastModified
                )
            }
        }

        fun defaultUriResolver(): (DownloadTaskEntity) -> Uri? = { task ->
            val localPath = task.localFilePath?.takeIf { it.isNotBlank() }
            when {
                localPath == null -> null
                !task.storageRootUri.isNullOrBlank() ||
                    localPath.startsWith(CONTENT_SCHEME_PREFIX) -> Uri.parse(localPath)

                localPath.startsWith(FILE_SCHEME_PREFIX) -> Uri.parse(localPath)
                else -> Uri.fromFile(File(localPath))
            }
        }

        private fun resolveLocationString(task: DownloadTaskEntity): String? {
            val localPath = task.localFilePath?.takeIf { it.isNotBlank() } ?: return null
            return when {
                !task.storageRootUri.isNullOrBlank() ||
                    localPath.startsWith(CONTENT_SCHEME_PREFIX) -> localPath

                localPath.startsWith(FILE_SCHEME_PREFIX) -> localPath
                else -> File(localPath).toURI().toString()
            }
        }

        private fun extractScheme(uriString: String): String? {
            val colonIndex = uriString.indexOf(':')
            if (colonIndex <= 0) return null
            return uriString.substring(0, colonIndex).lowercase()
        }

        private fun toFileFromLocation(localPath: String?): File? {
            val path = localPath?.takeIf { it.isNotBlank() } ?: return null
            if (path.startsWith(CONTENT_SCHEME_PREFIX)) {
                return null
            }
            if (path.startsWith(FILE_SCHEME_PREFIX)) {
                return runCatching { File(URI(path)) }.getOrNull()
            }
            return File(path)
        }

        private fun isUnmockedAndroidUriError(error: Throwable?): Boolean =
            error is RuntimeException &&
                (error.message?.contains("not mocked", ignoreCase = true) == true ||
                    error.message?.contains("Stub!", ignoreCase = true) == true)
    }
}
