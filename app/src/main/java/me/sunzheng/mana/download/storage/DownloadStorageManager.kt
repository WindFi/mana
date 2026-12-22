package me.sunzheng.mana.download.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.util.Log
import android.webkit.MimeTypeMap
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.sunzheng.mana.download.config.DownloadPathConfig
import me.sunzheng.mana.download.config.DownloadPreferences
import me.sunzheng.mana.download.db.DownloadDao
import me.sunzheng.mana.download.db.DownloadTaskEntity
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * 写探针校验通过的自定义 SAF 目录树元数据(供引擎在调度锁内提交偏好).
 */
internal data class ValidatedCustomTree(
    val treeUri: String,
    val displayLabel: String
)

/**
 * 已完成预检与必要跨根 `.part` 迁移的下载写入准备结果.
 */
data class PreparedDownloadTarget(
    val target: DownloadTarget,
    val initialBytes: Long,
    val initialLastModified: Long,
    val cleanupMigratedOldSource: () -> Unit,
    val finalDisplayName: String = ""
)

/**
 * 删除任务文件隔离句柄(供调度锁外安全清盘).
 */
data class IsolatedDeletionHandle(
    val defaultTrashFiles: List<File> = emptyList(),
    val safTrashUris: List<Uri> = emptyList(),
    val hadCustomStorage: Boolean = false
)

/**
 * 下载存储统一门面(架构设计文档 section 3.3.4 / T3).
 *
 * 职责:
 * 1. 默认目录与自定义 SAF 目录健康巡检([inspectCurrentStorage]);
 * 2. 两阶段无竞态路径切换原语([probeCustomTree] / [commitCustomSafPath] / [commitDefaultStorage])
 *    与探针失败撤权防配额泄漏(M-03);
 * 3. 可达性前置保护的 `.part` 快照([snapshotPart])与已完成视频校验([verifyCompletedTask])(B-01);
 * 4. 含跨存储根迁入字节预检与失败原子回滚的下载目标准备([prepareDownloadTarget])(B-03);
 * 5. 兼容已撤权/拔卡失联任务的容错隔离清盘([isolateTaskForDeletion] / [executeIsolatedCleanup])(M-05)
 *    与 `{当前配置 URI} U {任务表在用 URI}` 精准权限回收([pruneUnusedPersistedPermissions])(M-03).
 */
@Singleton
class DownloadStorageManager @Inject constructor(
    @ApplicationContext context: Context,
    private val preferences: DownloadPreferences,
    private val downloadDao: DownloadDao,
    private val permissionGate: StoragePermissionGate,
    @Named("downloadIo") private val downloadIoDispatcher: CoroutineDispatcher
) {
    companion object {
        private const val TAG = "DownloadStorageManager"
        const val DOWNLOAD_ROOT_DIR = "episode_downloads"
        private const val TRASH_PREFIX = ".trash-"
        private const val PROBE_PREFIX = ".mana_probe_"
        private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
        private const val MIGRATION_BUFFER_SIZE = 32 * 1024
        private val EXTENSION_REGEX = Regex("[a-z0-9]{1,5}")
    }

    private val appContext: Context = context.applicationContext
    private val contentResolver = appContext.contentResolver

    fun defaultDownloadRootDir(): File = File(
        appContext.getExternalFilesDir(null) ?: appContext.filesDir,
        DOWNLOAD_ROOT_DIR
    )

    /**
     * 检查当前生效下载路径的权限, 挂载态, 可写性与剩余可用字节.
     */
    suspend fun inspectCurrentStorage(): StorageHealth = withContext(downloadIoDispatcher) {
        val config = preferences.getPathConfig()
        if (!config.isCustomSaf) {
            return@withContext inspectDefaultStorage()
        }
        val label = config.customLabel.orEmpty()
        val treeUriStr = config.activeStorageRootUri
        if (treeUriStr.isNullOrBlank()) {
            return@withContext StorageHealth.Invalid(
                isCustomSaf = true,
                displayLabel = label,
                rootUri = null,
                reason = StorageIssueReason.SAF_PERMISSION_REVOKED
            )
        }
        val treeUri = Uri.parse(treeUriStr)
        val permissionIssue = permissionGate.checkCustomSafPermission(treeUri)
        if (permissionIssue != null) {
            return@withContext StorageHealth.Invalid(
                isCustomSaf = true,
                displayLabel = label,
                rootUri = treeUriStr,
                reason = permissionIssue
            )
        }
        val rootCheck = inspectSafTreeRoot(treeUri)
        if (rootCheck.issue != null) {
            return@withContext StorageHealth.Invalid(
                isCustomSaf = true,
                displayLabel = label,
                rootUri = treeUriStr,
                reason = rootCheck.issue
            )
        }
        val rootDocUri = rootCheck.rootDocUri ?: SafDocumentHelper.buildRootDocUri(treeUri)
        val availableBytes = querySafTreeAvailableBytes(treeUri, rootDocUri)
        val resolvedLabel = label.ifBlank { extractReadableLabel(treeUri, rootDocUri) }
        StorageHealth.Ready(
            isCustomSaf = true,
            displayLabel = resolvedLabel,
            rootUri = treeUriStr,
            availableBytes = availableBytes
        )
    }

    /**
     * 两阶段路径切换阶段 1(锁外调用, 不写 DownloadPreferences):
     * 申请持久化读写权限 + 创建写入并删除 `.mana_probe_<uuid>` 验证真实可写.
     *
     * 探针任一步骤失败时删除残留探针文档, 并对不在保留集中的试探 URI 立即释放持久化授权(M-03).
     */
    internal suspend fun probeCustomTree(treeUri: Uri): Result<ValidatedCustomTree> =
        withContext(downloadIoDispatcher) {
            if (permissionGate.requiresLegacyRuntimeStoragePermission() &&
                !permissionGate.hasLegacyRuntimeStoragePermissions()
            ) {
                return@withContext Result.failure(
                    StoragePermissionOrUnavailableException(StorageIssueReason.RUNTIME_PERMISSION_DENIED)
                )
            }
            val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val tookPermission = try {
                contentResolver.takePersistableUriPermission(treeUri, rwFlags)
                true
            } catch (e: SecurityException) {
                Log.w(TAG, "takePersistableUriPermission failed: $treeUri", e)
                return@withContext Result.failure(
                    StoragePermissionOrUnavailableException(StorageIssueReason.SAF_PERMISSION_REVOKED)
                )
            }

            var probeDocUri: Uri? = null
            var succeeded = false
            try {
                val rootDocUri = SafDocumentHelper.buildRootDocUri(treeUri)
                val probeName = "$PROBE_PREFIX${UUID.randomUUID()}"
                probeDocUri = DocumentsContract.createDocument(
                    contentResolver,
                    rootDocUri,
                    "application/octet-stream",
                    probeName
                ) ?: throw StoragePermissionOrUnavailableException(StorageIssueReason.NOT_WRITABLE)

                val output = contentResolver.openOutputStream(probeDocUri, "w")
                    ?: throw StoragePermissionOrUnavailableException(StorageIssueReason.NOT_WRITABLE)
                output.use { stream ->
                    stream.write(byteArrayOf(0x2A))
                    stream.flush()
                }
                val label = extractReadableLabel(treeUri, rootDocUri)
                succeeded = true
                Result.success(
                    ValidatedCustomTree(
                        treeUri = treeUri.toString(),
                        displayLabel = label
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                Log.w(TAG, "SAF write probe permission error: $treeUri", e)
                Result.failure(
                    StoragePermissionOrUnavailableException(StorageIssueReason.SAF_PERMISSION_REVOKED)
                )
            } catch (e: StoragePermissionOrUnavailableException) {
                Result.failure(e)
            } catch (e: Exception) {
                Log.w(TAG, "SAF write probe failed: $treeUri", e)
                Result.failure(
                    StoragePermissionOrUnavailableException(StorageIssueReason.NOT_WRITABLE)
                )
            } finally {
                if (probeDocUri != null) {
                    runCatching { DocumentsContract.deleteDocument(contentResolver, probeDocUri) }
                }
                if (!succeeded && tookPermission) {
                    val retained = currentRetainedCustomUris()
                    if (treeUri.toString() !in retained) {
                        runCatching {
                            contentResolver.releasePersistableUriPermission(treeUri, rwFlags)
                        }.onFailure {
                            Log.w(TAG, "release failed probe uri permission error: $treeUri", it)
                        }
                    }
                }
            }
        }

    /** 两阶段路径切换阶段 2(由引擎在调度 mutex 锁内且 pauseAllLocked 后调用). */
    internal fun commitCustomSafPath(validated: ValidatedCustomTree): DownloadPathConfig {
        preferences.setCustomSafPath(validated.treeUri, validated.displayLabel)
        pruneUnusedPersistedPermissions()
        return preferences.getPathConfig()
    }

    /** 切回默认路径提交(由引擎在调度 mutex 锁内且 pauseAllLocked 后调用). */
    internal fun commitDefaultStorage(): DownloadPathConfig {
        preferences.resetToDefaultPath()
        pruneUnusedPersistedPermissions()
        return preferences.getPathConfig()
    }

    /**
     * 回收未被引用的 SAF 持久化 URI 授权(M-03).
     *
     * 保留集合严格定义为 `{preferences.getPathConfig().activeStorageRootUri} U downloadDao.queryDistinctCustomStorageUris()`.
     */
    fun pruneUnusedPersistedPermissions() {
        val retained = currentRetainedCustomUris()
        runCatching { contentResolver.persistedUriPermissions }
            .getOrDefault(emptyList())
            .forEach { permission ->
                val uriStr = permission.uri.toString()
                if (uriStr !in retained) {
                    var flags = 0
                    if (permission.isReadPermission) {
                        flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
                    }
                    if (permission.isWritePermission) {
                        flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    }
                    if (flags != 0) {
                        runCatching {
                            contentResolver.releasePersistableUriPermission(permission.uri, flags)
                        }.onFailure {
                            Log.w(TAG, "release unused persisted uri failed: $uriStr", it)
                        }
                    }
                }
            }
    }

    /**
     * 获取任务 `.part` 分片快照: 先检跨版本权限与外置介质挂载态, 不可达时返回
     * [PartSnapshotResult.Unavailable] 以保护断点不被对账/冷启动误清空(B-01).
     */
    fun snapshotPart(task: DownloadTaskEntity): PartSnapshotResult {
        val rootUriStr = task.storageRootUri
        if (!rootUriStr.isNullOrBlank()) {
            val treeUri = Uri.parse(rootUriStr)
            val unavailable = checkCustomStorageUnavailableReason(treeUri)
            if (unavailable != null) {
                return PartSnapshotResult.Unavailable(unavailable)
            }
            val partPath = task.tempFilePath
            if (partPath.isNullOrBlank()) {
                return PartSnapshotResult.Accessible(FileSnapshot.MISSING)
            }
            return try {
                PartSnapshotResult.Accessible(
                    SafDocumentHelper.querySnapshot(contentResolver, Uri.parse(partPath))
                )
            } catch (e: SecurityException) {
                Log.w(TAG, "snapshotPart security error: $partPath", e)
                PartSnapshotResult.Unavailable(StorageIssueReason.SAF_PERMISSION_REVOKED)
            }
        }

        if (isDefaultExternalPathUnmounted(task.tempFilePath)) {
            return PartSnapshotResult.Unavailable(StorageIssueReason.MEDIA_UNMOUNTED)
        }
        val partPath = task.tempFilePath
        if (partPath.isNullOrBlank()) {
            return PartSnapshotResult.Accessible(FileSnapshot.MISSING)
        }
        val file = File(partPath)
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
        return PartSnapshotResult.Accessible(snapshot)
    }

    /**
     * 校验已完成任务的本地媒体文件完整性: 先检权限与外置介质挂载态,
     * 暂不可达时返回 [CompletedFileVerification.StorageUnavailable] 保护 Room COMPLETED 记录(B-01).
     */
    fun verifyCompletedTask(task: DownloadTaskEntity): CompletedFileVerification {
        val rootUriStr = task.storageRootUri
        if (!rootUriStr.isNullOrBlank()) {
            val treeUri = Uri.parse(rootUriStr)
            val unavailable = checkCustomStorageUnavailableReason(treeUri)
            if (unavailable != null) {
                return CompletedFileVerification.StorageUnavailable(unavailable)
            }
            val localPath = task.localFilePath
            if (localPath.isNullOrBlank()) {
                return CompletedFileVerification.DeletedExternally
            }
            val snapshot = try {
                SafDocumentHelper.querySnapshot(contentResolver, Uri.parse(localPath))
            } catch (e: SecurityException) {
                Log.w(TAG, "verifyCompletedTask security error: $localPath", e)
                return CompletedFileVerification.StorageUnavailable(
                    StorageIssueReason.SAF_PERMISSION_REVOKED
                )
            }
            return FileIntegrityPolicy.verifyCompleted(
                snapshot = snapshot,
                expectedTotalBytes = task.totalBytes,
                recordedLastModified = task.fileLastModified
            )
        }

        if (isDefaultExternalPathUnmounted(task.localFilePath)) {
            return CompletedFileVerification.StorageUnavailable(StorageIssueReason.MEDIA_UNMOUNTED)
        }
        val localPath = task.localFilePath
        if (localPath.isNullOrBlank()) {
            return CompletedFileVerification.DeletedExternally
        }
        val file = File(localPath)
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
        return FileIntegrityPolicy.verifyCompleted(
            snapshot = snapshot,
            expectedTotalBytes = task.totalBytes,
            recordedLastModified = task.fileLastModified
        )
    }

    fun resolveCompletedUri(task: DownloadTaskEntity): Uri? {
        val localPath = task.localFilePath?.takeIf { it.isNotBlank() } ?: return null
        return if (!task.storageRootUri.isNullOrBlank() || localPath.startsWith("content://")) {
            Uri.parse(localPath)
        } else {
            Uri.fromFile(File(localPath))
        }
    }

    fun deleteCompletedFileOnly(task: DownloadTaskEntity) {
        val localPath = task.localFilePath?.takeIf { it.isNotBlank() } ?: return
        runCatching {
            if (!task.storageRootUri.isNullOrBlank() || localPath.startsWith("content://")) {
                DocumentsContract.deleteDocument(contentResolver, Uri.parse(localPath))
            } else {
                val file = File(localPath)
                if (file.exists()) {
                    file.delete()
                }
            }
        }.onFailure {
            Log.w(TAG, "deleteCompletedFileOnly failed: $localPath", it)
        }
    }

    fun deletePartFileOnly(task: DownloadTaskEntity) {
        val tempPath = task.tempFilePath?.takeIf { it.isNotBlank() } ?: return
        runCatching {
            if (!task.storageRootUri.isNullOrBlank() || tempPath.startsWith("content://")) {
                DocumentsContract.deleteDocument(contentResolver, Uri.parse(tempPath))
            } else {
                val file = File(tempPath)
                if (file.exists()) {
                    file.delete()
                }
            }
        }.onFailure {
            Log.w(TAG, "deletePartFileOnly failed: $tempPath", it)
        }
    }

    /**
     * 准备下载写入目标:
     * 1. 校验当前存储健康度;
     * 2. 若发生跨存储根恢复且旧 `.part` 可达有效, 计入 `migrationBytes` 预检新目录可用空间(B-03);
     * 3. 跨根流式迁移失败(含 ENOSPC / IOException / CancellationException / 长度失配)时,
     *    立即删除新目录半成品 `.part`, 完好保留源 `.part` 与原 DB 记录后重抛异常(B-03);
     * 4. 返回延迟清理闭包 `cleanupMigratedOldSource`, 供调用方在 DB 落库后清理旧根 `.part`.
     */
    suspend fun prepareDownloadTarget(
        task: DownloadTaskEntity,
        videoFileId: UUID,
        fileName: String?,
        resolvedUrl: String,
        activePeersRemainingBytes: Long
    ): PreparedDownloadTarget = withContext(downloadIoDispatcher) {
        val health = inspectCurrentStorage()
        if (health is StorageHealth.Invalid) {
            throw StoragePermissionOrUnavailableException(health.reason)
        }
        val currentRootUri = health.rootUri
        val extension = resolveExtension(fileName, resolvedUrl)
        val partName = "$videoFileId.part"
        val finalName = "$videoFileId.$extension"
        val mimeType = resolveMimeType(extension)

        val target = buildDownloadTarget(
            currentRootUri = currentRootUri,
            episodeId = task.episodeId,
            partName = partName,
            finalName = finalName,
            mimeType = mimeType
        )
        val availableBytes = target.queryAvailableBytes()
            .takeIf { it >= 0L }
            ?: health.availableBytes

        val sameRoot = task.storageRootUri == currentRootUri
        if (sameRoot) {
            val currentSnap = target.currentPartSnapshot()
            val action = FileIntegrityPolicy.reconcilePausedOrFailedPart(
                snapshot = currentSnap,
                recordedDownloadedBytes = task.downloadedBytes,
                expectedTotalBytes = task.totalBytes,
                recordedLastModified = task.fileLastModified
            )
            if (action == PartReconcileAction.RESET_MODIFIED) {
                target.deletePart()
            }
            val effectiveSnap = target.currentPartSnapshot()
            val initialBytes = if (effectiveSnap.exists) effectiveSnap.length else 0L
            val initialLastModified = if (effectiveSnap.exists) effectiveSnap.lastModified else 0L
            val knownRemaining = if (task.totalBytes > 0L) {
                (task.totalBytes - initialBytes).coerceAtLeast(0L)
            } else {
                0L
            }
            DownloadSpacePolicy.checkPreflight(
                availableBytes = availableBytes,
                knownRemainingBytes = knownRemaining,
                activePeersRemainingBytes = activePeersRemainingBytes,
                migrationBytes = 0L
            )
            return@withContext PreparedDownloadTarget(
                target = target,
                initialBytes = initialBytes,
                initialLastModified = initialLastModified,
                cleanupMigratedOldSource = {},
                finalDisplayName = finalName
            )
        }

        // 跨存储根恢复: 检查源 .part 是否可达且完整可迁移
        val sourceSnapResult = snapshotPart(task)
        val sourceAction = FileIntegrityPolicy.reconcilePausedOrFailedPart(
            result = sourceSnapResult,
            recordedDownloadedBytes = task.downloadedBytes,
            expectedTotalBytes = task.totalBytes,
            recordedLastModified = task.fileLastModified
        )
        val canMigrateSource = sourceSnapResult is PartSnapshotResult.Accessible &&
            sourceAction == PartReconcileAction.KEEP &&
            sourceSnapResult.snapshot.exists &&
            sourceSnapResult.snapshot.length > 0L &&
            !task.tempFilePath.isNullOrBlank()
        val migrationBytes = if (canMigrateSource) {
            (sourceSnapResult as PartSnapshotResult.Accessible).snapshot.length
        } else {
            0L
        }
        val knownRemaining = if (task.totalBytes > 0L) {
            (task.totalBytes - migrationBytes).coerceAtLeast(0L)
        } else {
            0L
        }
        DownloadSpacePolicy.checkPreflight(
            availableBytes = availableBytes,
            knownRemainingBytes = knownRemaining,
            activePeersRemainingBytes = activePeersRemainingBytes,
            migrationBytes = migrationBytes
        )

        if (migrationBytes <= 0L) {
            target.deletePart()
            return@withContext PreparedDownloadTarget(
                target = target,
                initialBytes = 0L,
                initialLastModified = 0L,
                cleanupMigratedOldSource = {},
                finalDisplayName = finalName
            )
        }

        // 流式迁移源 .part -> 新目录 .part; 任何异常立即删除新目录半成品, 保留源 .part 与原 DB 记录
        var copiedBytes = 0L
        try {
            openSourcePartInputStream(task).use { input ->
                target.openPartSession(append = false, expectedOffset = 0L).use { session ->
                    val buffer = ByteArray(MIGRATION_BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        session.write(buffer, 0, read)
                        copiedBytes += read
                    }
                    session.flush()
                }
            }
            if (copiedBytes != migrationBytes) {
                throw IOException("migrated part length mismatch: $copiedBytes != $migrationBytes")
            }
        } catch (t: Throwable) {
            runCatching { target.deletePart() }
            throw t
        }

        val migratedSnapshot = target.currentPartSnapshot()
        PreparedDownloadTarget(
            target = target,
            initialBytes = copiedBytes,
            initialLastModified = migratedSnapshot.lastModified,
            cleanupMigratedOldSource = { deletePartFileOnly(task) },
            finalDisplayName = finalName
        )
    }

    /**
     * 锁内隔离待删任务文件(支持默认 File 与自定义 SAF `.trash-*` 隔离).
     *
     * 容错约束(M-05): 对已撤权/拔卡/目录丢失的失联任务捕获全部存储异常记录 `Log.w` 放行,
     * 绝不阻塞后续 Room 任务记录删除与闲置权限回收.
     */
    fun isolateTaskForDeletion(task: DownloadTaskEntity?, episodeId: UUID): IsolatedDeletionHandle {
        val defaultTrash = mutableListOf<File>()
        val safTrash = mutableListOf<Uri>()
        val hadCustom = !task?.storageRootUri.isNullOrBlank()

        runCatching {
            val defaultRoot = defaultDownloadRootDir()
            val defaultTemp = task?.tempFilePath?.takeUnless { it.startsWith("content://") }
            val defaultLocal = task?.localFilePath?.takeUnless { it.startsWith("content://") }
            defaultTrash.addAll(
                isolateDefaultFiles(
                    downloadRoot = defaultRoot,
                    episodeId = episodeId,
                    tempFilePath = defaultTemp,
                    localFilePath = defaultLocal
                )
            )
        }.onFailure { e ->
            logIgnorableStorageError("isolate default files failed episodeId=$episodeId", e)
        }

        val rootUriStr = task?.storageRootUri
        if (!rootUriStr.isNullOrBlank()) {
            runCatching {
                val treeUri = Uri.parse(rootUriStr)
                val rootDocUri = SafDocumentHelper.buildRootDocUri(treeUri)
                val episodeDirUri = SafDocumentHelper.findChildByDisplayName(
                    contentResolver = contentResolver,
                    treeUri = treeUri,
                    parentDocUri = rootDocUri,
                    displayName = episodeId.toString(),
                    requiredMimeType = DocumentsContract.Document.MIME_TYPE_DIR
                )
                if (episodeDirUri != null) {
                    val trashName = "$TRASH_PREFIX$episodeId-${UUID.randomUUID()}"
                    val renamed = runCatching {
                        DocumentsContract.renameDocument(contentResolver, episodeDirUri, trashName)
                    }.getOrNull()
                    safTrash.add(renamed ?: episodeDirUri)
                } else {
                    listOfNotNull(task.tempFilePath, task.localFilePath)
                        .filter { it.startsWith("content://") }
                        .distinct()
                        .forEach { uriStr -> safTrash.add(Uri.parse(uriStr)) }
                }
            }.onFailure { e ->
                logIgnorableStorageError("isolate SAF files failed episodeId=$episodeId", e)
            }
        }

        return IsolatedDeletionHandle(
            defaultTrashFiles = defaultTrash,
            safTrashUris = safTrash,
            hadCustomStorage = hadCustom
        )
    }

    /**
     * 锁外执行隔离后的实际删盘并回收闲置 SAF 持久化 URI 授权(M-05 & M-03).
     */
    suspend fun executeIsolatedCleanup(handle: IsolatedDeletionHandle) = withContext(downloadIoDispatcher) {
        handle.defaultTrashFiles.forEach { file ->
            runCatching {
                if (file.exists()) {
                    file.deleteRecursively()
                }
            }.onFailure { e ->
                logIgnorableStorageError("delete default trash failed: ${file.absolutePath}", e)
            }
        }
        handle.safTrashUris.forEach { uri ->
            runCatching {
                DocumentsContract.deleteDocument(contentResolver, uri)
            }.onFailure { e ->
                logIgnorableStorageError("delete SAF trash failed: $uri", e)
            }
        }
        pruneUnusedPersistedPermissions()
    }

    /** 冷启动清理默认目录与当前自定义 SAF 目录下残留的 `.trash-*` 孤儿条目. */
    fun cleanupOrphanedTrash() {
        runCatching {
            val defaultRoot = defaultDownloadRootDir()
            if (defaultRoot.isDirectory) {
                defaultRoot.listFiles { _, name -> name.startsWith(TRASH_PREFIX) }
                    ?.forEach { orphan -> runCatching { orphan.deleteRecursively() } }
            }
        }.onFailure { e ->
            logIgnorableStorageError("cleanup default orphaned trash failed", e)
        }

        val activeCustom = preferences.getPathConfig().activeStorageRootUri
        if (!activeCustom.isNullOrBlank()) {
            runCatching {
                val treeUri = Uri.parse(activeCustom)
                if (permissionGate.checkCustomSafPermission(treeUri) == null) {
                    val rootDocUri = SafDocumentHelper.buildRootDocUri(treeUri)
                    SafDocumentHelper.listChildrenByPrefix(
                        contentResolver = contentResolver,
                        treeUri = treeUri,
                        parentDocUri = rootDocUri,
                        prefix = TRASH_PREFIX
                    ).forEach { orphanUri ->
                        runCatching { DocumentsContract.deleteDocument(contentResolver, orphanUri) }
                    }
                }
            }.onFailure { e ->
                logIgnorableStorageError("cleanup SAF orphaned trash failed", e)
            }
        }
    }

    // ------------------------------------------------------------------ Offline recovery scan & sidecar

    /**
     * Scans only the requested [episodeIds] under the current valid storage root (OQ-1A).
     * Lists the root directory exactly once to avoid N+1 SAF IPC calls.
     */
    suspend fun scanCompletedMediaForEpisodes(
        episodeIds: Set<UUID>,
        preferredVideoFileIds: Map<UUID, Set<UUID>> = emptyMap()
    ): StorageScanResult<Map<UUID, ScannedMediaFile>> = withContext(downloadIoDispatcher) {
        val health = inspectCurrentStorage()
        if (health is StorageHealth.Invalid) {
            return@withContext StorageScanResult.Unavailable(health)
        }
        if (episodeIds.isEmpty()) {
            return@withContext StorageScanResult.Ready(emptyMap())
        }
        val currentRootUri = health.rootUri
        if (currentRootUri.isNullOrBlank()) {
            val result = scanDefaultRootForEpisodes(episodeIds, preferredVideoFileIds)
            return@withContext StorageScanResult.Ready(result)
        }
        try {
            val treeUri = Uri.parse(currentRootUri)
            val rootDocUri = SafDocumentHelper.buildRootDocUri(treeUri)
            val rootEntries = SafDocumentHelper.listChildEntries(contentResolver, treeUri, rootDocUri)
            val found = mutableMapOf<UUID, ScannedMediaFile>()
            rootEntries.forEach { dirEntry ->
                coroutineContext.ensureActive()
                if (!dirEntry.isDirectory) return@forEach
                val episodeId = DownloadRecoveryPolicy.parseUuidDirName(dirEntry.displayName)
                    ?: return@forEach
                if (episodeId !in episodeIds) return@forEach
                val children = SafDocumentHelper.listChildEntries(
                    contentResolver = contentResolver,
                    treeUri = treeUri,
                    parentDocUri = dirEntry.documentUri
                )
                val candidates = children.map { child ->
                    CandidateFileEntry(
                        displayName = child.displayName,
                        location = child.documentUri.toString(),
                        size = child.size,
                        lastModified = child.lastModified,
                        isDirectory = child.isDirectory,
                        canRead = true
                    )
                }
                val best = DownloadRecoveryPolicy.selectCompletedCandidate(
                    episodeId = episodeId,
                    candidates = candidates,
                    knownVideoFileIds = preferredVideoFileIds[episodeId].orEmpty(),
                    storageRootUri = currentRootUri
                )
                if (best != null) {
                    found[episodeId] = best
                }
            }
            StorageScanResult.Ready(found)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Log.w(TAG, "scanCompletedMediaForEpisodes permission revoked: $currentRootUri", e)
            StorageScanResult.Unavailable(
                StorageHealth.Invalid(
                    isCustomSaf = true,
                    displayLabel = health.displayLabel,
                    rootUri = currentRootUri,
                    reason = StorageIssueReason.SAF_PERMISSION_REVOKED
                )
            )
        }
    }

    /**
     * Scans all valid UUID subdirectories under the current valid storage root (OQ-1B).
     * Reads optional `.mana-meta.json` (capped at [DownloadRecoveryPolicy.MAX_META_FILE_BYTES])
     * and treats the physical completed video file as the sole source of truth.
     */
    suspend fun scanAllCompletedMediaInCurrentStorage(
        preferredVideoFileIdsProvider: (UUID) -> Set<UUID> = { emptySet() }
    ): StorageScanResult<List<ScannedEpisodeEntry>> = withContext(downloadIoDispatcher) {
        val health = inspectCurrentStorage()
        if (health is StorageHealth.Invalid) {
            return@withContext StorageScanResult.Unavailable(health)
        }
        val currentRootUri = health.rootUri
        if (currentRootUri.isNullOrBlank()) {
            val entries = scanDefaultRootAll(preferredVideoFileIdsProvider)
            return@withContext StorageScanResult.Ready(entries)
        }
        try {
            val treeUri = Uri.parse(currentRootUri)
            val rootDocUri = SafDocumentHelper.buildRootDocUri(treeUri)
            val rootEntries = SafDocumentHelper.listChildEntries(contentResolver, treeUri, rootDocUri)
            val results = mutableListOf<ScannedEpisodeEntry>()
            rootEntries.forEach { dirEntry ->
                coroutineContext.ensureActive()
                if (!dirEntry.isDirectory) return@forEach
                val episodeId = DownloadRecoveryPolicy.parseUuidDirName(dirEntry.displayName)
                    ?: return@forEach
                val children = SafDocumentHelper.listChildEntries(
                    contentResolver = contentResolver,
                    treeUri = treeUri,
                    parentDocUri = dirEntry.documentUri
                )
                val metaChild = children.firstOrNull {
                    !it.isDirectory && it.displayName == DownloadRecoveryPolicy.META_FILE_NAME
                }
                val meta = if (metaChild != null && metaChild.size <= DownloadRecoveryPolicy.MAX_META_FILE_BYTES) {
                    val raw = SafDocumentHelper.readSmallTextDocument(
                        contentResolver = contentResolver,
                        docUri = metaChild.documentUri,
                        knownSize = metaChild.size,
                        maxBytes = DownloadRecoveryPolicy.MAX_META_FILE_BYTES
                    )
                    DownloadRecoveryPolicy.parseEpisodeMeta(raw, episodeId)
                } else {
                    null
                }
                val knownIds = buildSet {
                    meta?.videoFileId?.let { idStr ->
                        DownloadRecoveryPolicy.parseCanonicalUuid(idStr)?.let(::add)
                    }
                    addAll(preferredVideoFileIdsProvider(episodeId))
                }
                val candidates = children.map { child ->
                    CandidateFileEntry(
                        displayName = child.displayName,
                        location = child.documentUri.toString(),
                        size = child.size,
                        lastModified = child.lastModified,
                        isDirectory = child.isDirectory,
                        canRead = true
                    )
                }
                val media = DownloadRecoveryPolicy.selectCompletedCandidate(
                    episodeId = episodeId,
                    candidates = candidates,
                    knownVideoFileIds = knownIds,
                    storageRootUri = currentRootUri
                ) ?: return@forEach
                results.add(ScannedEpisodeEntry(episodeId = episodeId, media = media, meta = meta))
            }
            StorageScanResult.Ready(results)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Log.w(TAG, "scanAllCompletedMediaInCurrentStorage permission revoked: $currentRootUri", e)
            StorageScanResult.Unavailable(
                StorageHealth.Invalid(
                    isCustomSaf = true,
                    displayLabel = health.displayLabel,
                    rootUri = currentRootUri,
                    reason = StorageIssueReason.SAF_PERMISSION_REVOKED
                )
            )
        }
    }

    /**
     * Best-effort write of `.mana-meta.json` under `<storageRoot>/<episodeId>/`.
     * Any failure is logged with `Log.w` and returns `false` without affecting completed state.
     */
    suspend fun writeEpisodeMetaSidecar(
        meta: DownloadEpisodeMeta,
        storageRootUri: String?
    ): Boolean = withContext(downloadIoDispatcher) {
        val episodeId = DownloadRecoveryPolicy.parseCanonicalUuid(meta.episodeId) ?: return@withContext false
        val encoded = DownloadRecoveryPolicy.encodeEpisodeMeta(meta)
        val encodedBytes = encoded.toByteArray(Charsets.UTF_8)
        if (!DownloadRecoveryPolicy.isMetaSizeWithinLimit(encodedBytes.size.toLong())) {
            Log.w(TAG, "episode meta sidecar exceeds size limit: episodeId=$episodeId size=${encodedBytes.size}")
            return@withContext false
        }
        try {
            if (storageRootUri.isNullOrBlank()) {
                val episodeDir = File(defaultDownloadRootDir(), episodeId.toString())
                if (!episodeDir.exists() && !episodeDir.mkdirs()) {
                    return@withContext false
                }
                val targetFile = File(episodeDir, DownloadRecoveryPolicy.META_FILE_NAME)
                val tempFile = File(episodeDir, "${DownloadRecoveryPolicy.META_FILE_NAME}.tmp")
                tempFile.writeBytes(encodedBytes)
                if (!tempFile.renameTo(targetFile)) {
                    targetFile.writeBytes(encodedBytes)
                    runCatching { tempFile.delete() }
                }
                true
            } else {
                val treeUri = Uri.parse(storageRootUri)
                val rootDocUri = SafDocumentHelper.buildRootDocUri(treeUri)
                val episodeDirUri = SafDocumentHelper.findOrCreateSubDirectory(
                    contentResolver = contentResolver,
                    treeUri = treeUri,
                    parentDocUri = rootDocUri,
                    dirName = episodeId.toString()
                )
                SafDocumentHelper.writeOrReplaceTextDocument(
                    contentResolver = contentResolver,
                    treeUri = treeUri,
                    parentDocUri = episodeDirUri,
                    displayName = DownloadRecoveryPolicy.META_FILE_NAME,
                    mimeType = DownloadRecoveryPolicy.META_MIME_TYPE,
                    content = encoded
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "writeEpisodeMetaSidecar failed episodeId=$episodeId", e)
            false
        }
    }

    private suspend fun scanDefaultRootForEpisodes(
        episodeIds: Set<UUID>,
        preferredVideoFileIds: Map<UUID, Set<UUID>>
    ): Map<UUID, ScannedMediaFile> {
        val rootDir = defaultDownloadRootDir()
        if (!rootDir.isDirectory) return emptyMap()
        val found = mutableMapOf<UUID, ScannedMediaFile>()
        rootDir.listFiles()?.forEach { dir ->
            coroutineContext.ensureActive()
            if (!dir.isDirectory) return@forEach
            val episodeId = DownloadRecoveryPolicy.parseUuidDirName(dir.name) ?: return@forEach
            if (episodeId !in episodeIds) return@forEach
            val candidates = dir.listFiles().orEmpty().map { file ->
                CandidateFileEntry(
                    displayName = file.name,
                    location = file.absolutePath,
                    size = file.length(),
                    lastModified = file.lastModified(),
                    isDirectory = file.isDirectory,
                    canRead = file.canRead()
                )
            }
            val best = DownloadRecoveryPolicy.selectCompletedCandidate(
                episodeId = episodeId,
                candidates = candidates,
                knownVideoFileIds = preferredVideoFileIds[episodeId].orEmpty(),
                storageRootUri = null
            )
            if (best != null) {
                found[episodeId] = best
            }
        }
        return found
    }

    private suspend fun scanDefaultRootAll(
        preferredVideoFileIdsProvider: (UUID) -> Set<UUID>
    ): List<ScannedEpisodeEntry> {
        val rootDir = defaultDownloadRootDir()
        if (!rootDir.isDirectory) return emptyList()
        val results = mutableListOf<ScannedEpisodeEntry>()
        rootDir.listFiles()?.forEach { dir ->
            coroutineContext.ensureActive()
            if (!dir.isDirectory) return@forEach
            val episodeId = DownloadRecoveryPolicy.parseUuidDirName(dir.name) ?: return@forEach
            val children = dir.listFiles().orEmpty()
            val metaFile = children.firstOrNull {
                it.isFile && it.name == DownloadRecoveryPolicy.META_FILE_NAME
            }
            val meta = if (metaFile != null && DownloadRecoveryPolicy.isMetaSizeWithinLimit(metaFile.length())) {
                val raw = runCatching { metaFile.readText(Charsets.UTF_8) }.getOrNull()
                DownloadRecoveryPolicy.parseEpisodeMeta(raw, episodeId)
            } else {
                null
            }
            val knownIds = buildSet {
                meta?.videoFileId?.let { idStr ->
                    DownloadRecoveryPolicy.parseCanonicalUuid(idStr)?.let(::add)
                }
                addAll(preferredVideoFileIdsProvider(episodeId))
            }
            val candidates = children.map { file ->
                CandidateFileEntry(
                    displayName = file.name,
                    location = file.absolutePath,
                    size = file.length(),
                    lastModified = file.lastModified(),
                    isDirectory = file.isDirectory,
                    canRead = file.canRead()
                )
            }
            val media = DownloadRecoveryPolicy.selectCompletedCandidate(
                episodeId = episodeId,
                candidates = candidates,
                knownVideoFileIds = knownIds,
                storageRootUri = null
            ) ?: return@forEach
            results.add(ScannedEpisodeEntry(episodeId = episodeId, media = media, meta = meta))
        }
        return results
    }

    // ------------------------------------------------------------------ 内部辅助

    private fun inspectDefaultStorage(): StorageHealth {
        val rootDir = defaultDownloadRootDir()
        if (!rootDir.exists()) {
            rootDir.mkdirs()
        }
        if (!rootDir.isDirectory || !rootDir.canWrite()) {
            return StorageHealth.Invalid(
                isCustomSaf = false,
                displayLabel = "",
                rootUri = null,
                reason = StorageIssueReason.NOT_WRITABLE
            )
        }
        return StorageHealth.Ready(
            isCustomSaf = false,
            displayLabel = "",
            rootUri = null,
            availableBytes = FileDownloadTarget.defaultAvailableBytes(rootDir)
        )
    }

    private data class SafTreeRootCheck(
        val rootDocUri: Uri?,
        val issue: StorageIssueReason?
    )

    private fun inspectSafTreeRoot(treeUri: Uri): SafTreeRootCheck {
        return try {
            val rootDocUri = SafDocumentHelper.buildRootDocUri(treeUri)
            val exists = SafDocumentHelper.documentExists(contentResolver, rootDocUri)
            if (!exists) {
                val reason = if (isLikelyUnmountedRemovableTree(treeUri)) {
                    StorageIssueReason.MEDIA_UNMOUNTED
                } else {
                    StorageIssueReason.DIRECTORY_MISSING
                }
                return SafTreeRootCheck(rootDocUri = null, issue = reason)
            }
            val flags = SafDocumentHelper.queryFlags(contentResolver, rootDocUri)
            if (flags != null && (flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) == 0) {
                return SafTreeRootCheck(rootDocUri = rootDocUri, issue = StorageIssueReason.NOT_WRITABLE)
            }
            SafTreeRootCheck(rootDocUri = rootDocUri, issue = null)
        } catch (e: SecurityException) {
            Log.w(TAG, "inspectSafTreeRoot security error: $treeUri", e)
            SafTreeRootCheck(rootDocUri = null, issue = StorageIssueReason.SAF_PERMISSION_REVOKED)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "inspectSafTreeRoot unavailable: $treeUri", e)
            val reason = if (isLikelyUnmountedRemovableTree(treeUri)) {
                StorageIssueReason.MEDIA_UNMOUNTED
            } else {
                StorageIssueReason.DIRECTORY_MISSING
            }
            SafTreeRootCheck(rootDocUri = null, issue = reason)
        } catch (e: FileNotFoundException) {
            val reason = if (isLikelyUnmountedRemovableTree(treeUri)) {
                StorageIssueReason.MEDIA_UNMOUNTED
            } else {
                StorageIssueReason.DIRECTORY_MISSING
            }
            SafTreeRootCheck(rootDocUri = null, issue = reason)
        } catch (e: Exception) {
            Log.w(TAG, "inspectSafTreeRoot unexpected error: $treeUri", e)
            SafTreeRootCheck(rootDocUri = null, issue = StorageIssueReason.DIRECTORY_MISSING)
        }
    }

    /**
     * 仅判定权限撤回与外置卷卸载等"存储暂不可达"场景(不含用户手动删目录, 后者按外部删除对账).
     */
    private fun checkCustomStorageUnavailableReason(treeUri: Uri): StorageIssueReason? {
        val permIssue = permissionGate.checkCustomSafPermission(treeUri)
        if (permIssue != null) {
            return permIssue
        }
        return try {
            val rootDocUri = SafDocumentHelper.buildRootDocUri(treeUri)
            if (!SafDocumentHelper.documentExists(contentResolver, rootDocUri) &&
                isLikelyUnmountedRemovableTree(treeUri)
            ) {
                StorageIssueReason.MEDIA_UNMOUNTED
            } else {
                null
            }
        } catch (e: SecurityException) {
            StorageIssueReason.SAF_PERMISSION_REVOKED
        } catch (e: Exception) {
            if (isLikelyUnmountedRemovableTree(treeUri)) {
                StorageIssueReason.MEDIA_UNMOUNTED
            } else {
                null
            }
        }
    }

    private fun isLikelyUnmountedRemovableTree(treeUri: Uri): Boolean {
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return false
        val volumeId = treeDocId.substringBefore(':', "")
        if (volumeId.isBlank()) return false
        if (volumeId.equals("primary", ignoreCase = true)) {
            return Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED
        }
        if (treeUri.authority == EXTERNAL_STORAGE_AUTHORITY) {
            val mountDir = File("/storage/$volumeId")
            return !mountDir.exists() || !mountDir.isDirectory
        }
        return false
    }

    private fun isDefaultExternalPathUnmounted(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val internalPrefix = appContext.filesDir.absolutePath
        if (path.startsWith(internalPrefix)) return false
        val externalRoot = appContext.getExternalFilesDir(null) ?: return true
        return path.startsWith(externalRoot.absolutePath) &&
            Environment.getExternalStorageState(externalRoot) != Environment.MEDIA_MOUNTED
    }

    private fun querySafTreeAvailableBytes(treeUri: Uri, rootDocUri: Uri): Long {
        val existingChild = SafDocumentHelper.findFirstRegularFileChild(
            contentResolver = contentResolver,
            treeUri = treeUri,
            parentDocUri = rootDocUri
        )
        if (existingChild != null) {
            val bytes = SafDocumentHelper.queryAvailableBytesFromDocument(contentResolver, existingChild)
            if (bytes >= 0L) {
                return bytes
            }
        }
        mapExternalStorageTreeToFile(treeUri)?.let { mappedDir ->
            val bytes = FileDownloadTarget.defaultAvailableBytes(mappedDir)
            if (bytes >= 0L) {
                return bytes
            }
        }
        // 第三方 SAF Provider 且目录下尚无文件时, 创建空探针文档通过 Os.fstatvfs 测算卷剩余空间后立即清理
        var statProbe: Uri? = null
        return try {
            statProbe = DocumentsContract.createDocument(
                contentResolver,
                rootDocUri,
                "application/octet-stream",
                "$PROBE_PREFIX${UUID.randomUUID()}"
            )
            if (statProbe != null) {
                SafDocumentHelper.queryAvailableBytesFromDocument(contentResolver, statProbe)
            } else {
                DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
            }
        } catch (e: Exception) {
            DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
        } finally {
            if (statProbe != null) {
                runCatching { DocumentsContract.deleteDocument(contentResolver, statProbe) }
            }
        }
    }

    private fun mapExternalStorageTreeToFile(treeUri: Uri): File? {
        if (treeUri.authority != EXTERNAL_STORAGE_AUTHORITY) return null
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return null
        val parts = treeDocId.split(':', limit = 2)
        if (parts.isEmpty()) return null
        val volumeId = parts[0]
        val relative = parts.getOrNull(1).orEmpty()
        val base = if (volumeId.equals("primary", ignoreCase = true)) {
            @Suppress("DEPRECATION")
            Environment.getExternalStorageDirectory()
        } else {
            File("/storage/$volumeId")
        }
        val candidate = if (relative.isBlank()) base else File(base, relative)
        return candidate.takeIf { it.exists() } ?: base.takeIf { it.exists() }
    }

    private fun extractReadableLabel(treeUri: Uri, rootDocUri: Uri): String {
        val displayName = SafDocumentHelper.queryDisplayName(contentResolver, rootDocUri)
        if (!displayName.isNullOrBlank()) {
            return displayName
        }
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        if (!treeDocId.isNullOrBlank()) {
            val cleaned = treeDocId.substringAfter(':', treeDocId).trim('/')
            if (cleaned.isNotBlank()) {
                return cleaned
            }
            return treeDocId
        }
        return treeUri.lastPathSegment ?: treeUri.toString()
    }

    private fun currentRetainedCustomUris(): Set<String> {
        val active = preferences.getPathConfig().activeStorageRootUri
        val inUse = runCatching { downloadDao.queryDistinctCustomStorageUris() }.getOrDefault(emptyList())
        return buildSet {
            if (!active.isNullOrBlank()) {
                add(active)
            }
            inUse.forEach { uri ->
                if (uri.isNotBlank()) {
                    add(uri)
                }
            }
        }
    }

    private fun buildDownloadTarget(
        currentRootUri: String?,
        episodeId: UUID,
        partName: String,
        finalName: String,
        mimeType: String
    ): DownloadTarget {
        if (currentRootUri.isNullOrBlank()) {
            val episodeDir = File(defaultDownloadRootDir(), episodeId.toString())
            episodeDir.mkdirs()
            return FileDownloadTarget(
                partFile = File(episodeDir, partName),
                finalFile = File(episodeDir, finalName),
                storageRootUri = null
            )
        }
        val treeUri = Uri.parse(currentRootUri)
        val rootDocUri = SafDocumentHelper.buildRootDocUri(treeUri)
        val episodeDirUri = SafDocumentHelper.findOrCreateSubDirectory(
            contentResolver = contentResolver,
            treeUri = treeUri,
            parentDocUri = rootDocUri,
            dirName = episodeId.toString()
        )
        return SafDownloadTarget(
            contentResolver = contentResolver,
            treeUri = treeUri,
            episodeDirUri = episodeDirUri,
            partDisplayName = partName,
            finalDisplayName = finalName,
            finalMimeType = mimeType,
            fallbackAvailableBytesProvider = { querySafTreeAvailableBytes(treeUri, rootDocUri) }
        )
    }

    private fun openSourcePartInputStream(task: DownloadTaskEntity): InputStream {
        val tempPath = task.tempFilePath
            ?: throw IOException("missing source part path for migration")
        return if (!task.storageRootUri.isNullOrBlank() || tempPath.startsWith("content://")) {
            contentResolver.openInputStream(Uri.parse(tempPath))
                ?: throw IOException("cannot open SAF source part: $tempPath")
        } else {
            FileInputStream(File(tempPath))
        }
    }

    private fun isolateDefaultFiles(
        downloadRoot: File,
        episodeId: UUID,
        tempFilePath: String?,
        localFilePath: String?
    ): List<File> {
        val targets = mutableListOf<File>()
        val episodeDir = File(downloadRoot, episodeId.toString())
        val canonicalEpisodeDir = runCatching { episodeDir.canonicalFile }.getOrNull()
        if (episodeDir.exists()) {
            val trashDir = File(downloadRoot, "$TRASH_PREFIX$episodeId-${UUID.randomUUID()}")
            if (episodeDir.renameTo(trashDir)) {
                targets.add(trashDir)
            } else {
                runCatching { episodeDir.deleteRecursively() }
            }
        }
        listOfNotNull(tempFilePath?.let { File(it) }, localFilePath?.let { File(it) }).forEach { file ->
            if (!file.exists()) return@forEach
            val canonicalFile = runCatching { file.canonicalFile }.getOrNull()
            if (canonicalEpisodeDir != null &&
                canonicalFile != null &&
                canonicalFile.path.startsWith(canonicalEpisodeDir.path + File.separator)
            ) {
                return@forEach
            }
            val parent = file.parentFile
            val trashFile = if (parent != null) {
                File(parent, "$TRASH_PREFIX${UUID.randomUUID()}-${file.name}")
            } else {
                null
            }
            if (trashFile != null && file.renameTo(trashFile)) {
                targets.add(trashFile)
            } else {
                runCatching { file.delete() }
            }
        }
        return targets
    }

    private fun resolveExtension(fileName: String?, url: String?): String {
        val fromName = fileName?.substringAfterLast('/')
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.matches(EXTENSION_REGEX) }
        if (fromName != null) return fromName
        val fromUrl = url?.substringBefore('?')
            ?.substringAfterLast('/')
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.matches(EXTENSION_REGEX) }
        return fromUrl ?: "mp4"
    }

    private fun resolveMimeType(extension: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: when (extension) {
                "mp4" -> "video/mp4"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                else -> "video/*"
            }

    private fun logIgnorableStorageError(message: String, error: Throwable) {
        when (error) {
            is SecurityException,
            is IllegalArgumentException,
            is FileNotFoundException,
            is UnsupportedOperationException,
            is IOException -> Log.w(TAG, message, error)
            else -> Log.e(TAG, "unexpected storage cleanup error: $message", error)
        }
    }
}
