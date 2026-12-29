package me.sunzheng.mana.download.storage

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * 正式文件转正结果(架构设计文档 section 3.3.4).
 */
data class CompletedFileResult(
    val finalLocation: String,
    val size: Long,
    val lastModified: Long
)

/**
 * `.part` 流式写入会话契约.
 */
interface PartWriteSession : Closeable {
    fun write(buffer: ByteArray, offset: Int, length: Int)
    fun flush()

    /** 节流点实时校验底层文件/文档未遭外部删除或截断/篡改, 违背时抛 [ExternalFileTamperedException]. */
    fun checkAliveAndIntegrity(expectedWrittenBytes: Long)
}

/**
 * 下载写入目标双后端抽象(`File` 与 `SAF` 统一实现).
 */
interface DownloadTarget {
    val storageRootUri: String?
    val partLocation: String
    fun currentPartSnapshot(): FileSnapshot
    fun deletePart()
    fun queryAvailableBytes(): Long
    fun openPartSession(append: Boolean, expectedOffset: Long): PartWriteSession
    fun finalizeToCompleted(verifiedTotalBytes: Long): CompletedFileResult
}

/**
 * 默认应用专属目录 `File` 后端实现.
 *
 * 关键约束(B-04): 内部严禁调用 `android.util.Log`, 并支持注入 [availableBytesProvider],
 * 保障纯 JVM 单元测试可直接运行并覆盖空间充足/不足/满盘回退分支.
 */
internal class FileDownloadTarget(
    private val partFile: File,
    private val finalFile: File,
    override val storageRootUri: String? = null,
    private val availableBytesProvider: (File) -> Long = Companion::defaultAvailableBytes,
    private val tryRename: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
    private val streamCopy: (File, File) -> Unit = Companion::defaultStreamCopy
) : DownloadTarget {

    companion object {
        private const val COPY_BUFFER_SIZE = 32 * 1024

        /**
         * 默认可用空间查询: 优先走 Android [StatFs] (校验 `totalBytes > 0L` 以区分布桩 0 与真机满盘 0B),
         * 在纯 JVM 单测环境抛出未 Mock 异常或返回全 0 时安全回退至 JDK [File.getUsableSpace].
         */
        fun defaultAvailableBytes(targetOrDir: File): Long {
            val existing = findExistingParent(targetOrDir)
                ?: return DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
            val fromStatFs = runCatching {
                val stat = StatFs(existing.absolutePath)
                if (stat.totalBytes > 0L) stat.availableBytes else null
            }.getOrNull()
            if (fromStatFs != null) {
                return fromStatFs
            }
            return runCatching {
                if (existing.totalSpace > 0L) {
                    existing.usableSpace
                } else {
                    DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
                }
            }.getOrDefault(DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES)
        }

        private fun findExistingParent(file: File): File? {
            var current: File? = file
            while (current != null && !current.exists()) {
                current = current.parentFile
            }
            return current
        }

        private fun defaultStreamCopy(source: File, target: File) {
            FileInputStream(source).use { input ->
                FileOutputStream(target, false).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
        }
    }

    override val partLocation: String
        get() = partFile.absolutePath

    override fun currentPartSnapshot(): FileSnapshot {
        if (!partFile.exists()) {
            return FileSnapshot.MISSING
        }
        return FileSnapshot(
            exists = true,
            canRead = partFile.canRead(),
            length = partFile.length(),
            lastModified = partFile.lastModified()
        )
    }

    override fun deletePart() {
        runCatching {
            if (partFile.exists()) {
                partFile.delete()
            }
        }
    }

    override fun queryAvailableBytes(): Long = availableBytesProvider(partFile)

    override fun openPartSession(append: Boolean, expectedOffset: Long): PartWriteSession {
        partFile.parentFile?.mkdirs()
        if (append) {
            if (expectedOffset > 0L && !partFile.exists()) {
                throw ExternalFileTamperedException(deleted = true)
            }
            val currentLength = if (partFile.exists()) partFile.length() else 0L
            if (currentLength != expectedOffset) {
                throw ExternalFileTamperedException(deleted = false)
            }
        }
        val output = FileOutputStream(partFile, append)
        return FilePartWriteSession(partFile, output)
    }

    override fun finalizeToCompleted(verifiedTotalBytes: Long): CompletedFileResult {
        if (!partFile.exists()) {
            throw ExternalFileTamperedException(deleted = true)
        }
        val actualLength = partFile.length()
        if (actualLength <= 0L) {
            throw IOException("empty part file: ${partFile.name}")
        }
        if (verifiedTotalBytes > 0L && actualLength != verifiedTotalBytes) {
            throw ExternalFileTamperedException(deleted = false)
        }
        finalFile.parentFile?.mkdirs()
        if (finalFile.exists() && !finalFile.delete()) {
            throw IOException("cannot delete existing target: ${finalFile.name}")
        }
        if (tryRename(partFile, finalFile)) {
            return CompletedFileResult(
                finalLocation = finalFile.absolutePath,
                size = finalFile.length(),
                lastModified = finalFile.lastModified()
            )
        }
        try {
            streamCopy(partFile, finalFile)
            val copiedLength = finalFile.length()
            if (copiedLength != actualLength) {
                throw IOException("copied file length mismatch: $copiedLength != $actualLength")
            }
        } catch (t: Throwable) {
            runCatching {
                if (finalFile.exists()) {
                    finalFile.delete()
                }
            }
            throw t
        }
        runCatching { partFile.delete() }
        return CompletedFileResult(
            finalLocation = finalFile.absolutePath,
            size = finalFile.length(),
            lastModified = finalFile.lastModified()
        )
    }

    private class FilePartWriteSession(
        private val partFile: File,
        private val output: FileOutputStream
    ) : PartWriteSession {

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            output.write(buffer, offset, length)
        }

        override fun flush() {
            output.flush()
        }

        override fun checkAliveAndIntegrity(expectedWrittenBytes: Long) {
            output.flush()
            if (!partFile.exists()) {
                throw ExternalFileTamperedException(deleted = true)
            }
            val diskLength = partFile.length()
            val channelSize = runCatching { output.channel.size() }.getOrDefault(expectedWrittenBytes)
            if (diskLength != expectedWrittenBytes || channelSize != expectedWrittenBytes) {
                throw ExternalFileTamperedException(deleted = false)
            }
        }

        override fun close() {
            output.close()
        }
    }
}

/**
 * 自定义 SAF 目录树后端实现(API 21..36 统一支持共享存储与外置 SD 卡).
 *
 * - 按 `COLUMN_DISPLAY_NAME` 查找复用 `.part` 文档避免产生 `(1)` 重复文件;
 * - 追加写使用 `"rw"` + `Os.fstat` + `Os.lseek` + `AutoCloseOutputStream` 杜绝句柄泄漏;
 * - 转正优先 `DocumentsContract.renameDocument`, 返回 null 或抛出不支持/非法状态异常时
 *   安全退化为流式拷贝转正(拷贝失败删除残缺目标并完好保留 `.part`).
 */
internal class SafDownloadTarget(
    private val contentResolver: ContentResolver,
    private val treeUri: Uri,
    private val episodeDirUri: Uri,
    private val partDisplayName: String,
    private val finalDisplayName: String,
    private val finalMimeType: String,
    initialPartDocUri: Uri? = null,
    private val fallbackAvailableBytesProvider: () -> Long = {
        DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
    }
) : DownloadTarget {

    companion object {
        private const val TAG = "SafDownloadTarget"
        private const val PART_MIME_TYPE = "application/octet-stream"
        private const val COPY_BUFFER_SIZE = 32 * 1024
        private const val DOC_EXISTENCE_CHECK_INTERVAL_MS = 1_000L
    }

    @Volatile
    private var currentPartDocUri: Uri? = initialPartDocUri

    override val storageRootUri: String
        get() = treeUri.toString()

    override val partLocation: String
        get() = ensurePartDocUri().toString()

    override fun currentPartSnapshot(): FileSnapshot {
        val docUri = resolveExistingPartDocUri() ?: return FileSnapshot.MISSING
        return SafDocumentHelper.querySnapshot(contentResolver, docUri)
    }

    override fun deletePart() {
        val docUri = runCatching { resolveExistingPartDocUri() }.getOrNull()
        currentPartDocUri = null
        if (docUri != null) {
            runCatching {
                DocumentsContract.deleteDocument(contentResolver, docUri)
            }.onFailure {
                Log.w(TAG, "delete SAF part failed: $docUri", it)
            }
        }
    }

    override fun queryAvailableBytes(): Long {
        val docUri = runCatching { resolveExistingPartDocUri() }.getOrNull()
        if (docUri != null) {
            val bytes = SafDocumentHelper.queryAvailableBytesFromDocument(contentResolver, docUri)
            if (bytes >= 0L) {
                return bytes
            }
        }
        return fallbackAvailableBytesProvider()
    }

    override fun openPartSession(append: Boolean, expectedOffset: Long): PartWriteSession {
        if (append) {
            val existingUri = resolveExistingPartDocUri()
            val docUri = when {
                existingUri != null -> existingUri
                expectedOffset > 0L -> throw ExternalFileTamperedException(deleted = true)
                else -> ensurePartDocUri()
            }
            val pfd = contentResolver.openFileDescriptor(docUri, "rw")
                ?: throw IOException("failed to open SAF pfd for append: $docUri")
            try {
                val stat = Os.fstat(pfd.fileDescriptor)
                if (stat.st_size != expectedOffset) {
                    throw ExternalFileTamperedException(deleted = false)
                }
                Os.lseek(pfd.fileDescriptor, expectedOffset, OsConstants.SEEK_SET)
            } catch (t: Throwable) {
                runCatching { pfd.close() }
                throw t
            }
            return SafPartWriteSession(contentResolver, docUri, pfd)
        }

        // append = false: 优先尝试 "rwt" + ftruncate(0), 不兼容时删旧建新
        var docUri = ensurePartDocUri()
        val truncatedPfd = openTruncatedPfdOrNull(docUri)
        if (truncatedPfd != null) {
            return SafPartWriteSession(contentResolver, docUri, truncatedPfd)
        }
        deletePart()
        docUri = createFreshPartDocUri()
        val pfd = contentResolver.openFileDescriptor(docUri, "rw")
            ?: contentResolver.openFileDescriptor(docUri, "w")
            ?: throw IOException("failed to open fresh SAF pfd: $docUri")
        return SafPartWriteSession(contentResolver, docUri, pfd)
    }

    override fun finalizeToCompleted(verifiedTotalBytes: Long): CompletedFileResult {
        val partUri = resolveExistingPartDocUri()
            ?: throw ExternalFileTamperedException(deleted = true)
        val partSnapshot = SafDocumentHelper.querySnapshot(contentResolver, partUri)
        if (!partSnapshot.exists) {
            throw ExternalFileTamperedException(deleted = true)
        }
        val actualLength = partSnapshot.length
        if (actualLength <= 0L) {
            throw IOException("empty SAF part document: $partUri")
        }
        if (verifiedTotalBytes > 0L && actualLength != verifiedTotalBytes) {
            throw ExternalFileTamperedException(deleted = false)
        }

        // 先删除同目录下同名残留正式文档, 避免系统自动改名为 "(1)"
        SafDocumentHelper.findChildByDisplayName(
            contentResolver = contentResolver,
            treeUri = treeUri,
            parentDocUri = episodeDirUri,
            displayName = finalDisplayName
        )?.let { existingFinal ->
            if (existingFinal != partUri) {
                runCatching { DocumentsContract.deleteDocument(contentResolver, existingFinal) }
            }
        }

        val renamedUri = try {
            DocumentsContract.renameDocument(contentResolver, partUri, finalDisplayName)
        } catch (e: UnsupportedOperationException) {
            Log.w(TAG, "SAF renameDocument unsupported, fallback to stream copy", e)
            null
        } catch (e: IllegalStateException) {
            Log.w(TAG, "SAF renameDocument illegal state, fallback to stream copy", e)
            null
        }

        if (renamedUri != null) {
            val renamedSnapshot = SafDocumentHelper.querySnapshot(contentResolver, renamedUri)
            if (!renamedSnapshot.exists || renamedSnapshot.length != actualLength) {
                throw IOException(
                    "renamed SAF document verification failed: length=${renamedSnapshot.length} expected=$actualLength"
                )
            }
            currentPartDocUri = null
            return CompletedFileResult(
                finalLocation = renamedUri.toString(),
                size = renamedSnapshot.length,
                lastModified = renamedSnapshot.lastModified
            )
        }

        // M-02: renameDocument 返回 null 或抛出不支持/非法状态异常时统一退化为流式拷贝转正
        val finalDocUri = DocumentsContract.createDocument(
            contentResolver,
            episodeDirUri,
            finalMimeType,
            finalDisplayName
        ) ?: throw IOException("failed to create SAF final document: $finalDisplayName")

        try {
            var copiedBytes = 0L
            val input = contentResolver.openInputStream(partUri)
                ?: throw IOException("failed to open SAF part input stream: $partUri")
            input.use { src ->
                val output = contentResolver.openOutputStream(finalDocUri, "w")
                    ?: throw IOException("failed to open SAF final output stream: $finalDocUri")
                output.use { dst ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        val read = src.read(buffer)
                        if (read == -1) break
                        dst.write(buffer, 0, read)
                        copiedBytes += read
                    }
                    dst.flush()
                }
            }
            if (copiedBytes != actualLength) {
                throw IOException("SAF copied length mismatch: $copiedBytes != $actualLength")
            }
            val finalSnapshot = SafDocumentHelper.querySnapshot(contentResolver, finalDocUri)
            if (!finalSnapshot.exists || (finalSnapshot.length > 0L && finalSnapshot.length != actualLength)) {
                throw IOException(
                    "SAF final document mismatch after copy: length=${finalSnapshot.length} expected=$actualLength"
                )
            }
            runCatching { DocumentsContract.deleteDocument(contentResolver, partUri) }
            currentPartDocUri = null
            return CompletedFileResult(
                finalLocation = finalDocUri.toString(),
                size = actualLength,
                lastModified = finalSnapshot.lastModified
            )
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(contentResolver, finalDocUri) }
            throw t
        }
    }

    private fun resolveExistingPartDocUri(): Uri? {
        val cached = currentPartDocUri
        if (cached != null && SafDocumentHelper.documentExists(contentResolver, cached)) {
            return cached
        }
        val found = SafDocumentHelper.findChildByDisplayName(
            contentResolver = contentResolver,
            treeUri = treeUri,
            parentDocUri = episodeDirUri,
            displayName = partDisplayName
        )
        currentPartDocUri = found
        return found
    }

    private fun ensurePartDocUri(): Uri =
        resolveExistingPartDocUri() ?: createFreshPartDocUri()

    private fun createFreshPartDocUri(): Uri {
        val created = DocumentsContract.createDocument(
            contentResolver,
            episodeDirUri,
            PART_MIME_TYPE,
            partDisplayName
        ) ?: throw IOException("failed to create SAF part document: $partDisplayName")
        currentPartDocUri = created
        return created
    }

    private fun openTruncatedPfdOrNull(docUri: Uri): ParcelFileDescriptor? {
        var pfd: ParcelFileDescriptor? = null
        return try {
            pfd = contentResolver.openFileDescriptor(docUri, "rwt") ?: return null
            Os.ftruncate(pfd.fileDescriptor, 0L)
            pfd
        } catch (e: SecurityException) {
            runCatching { pfd?.close() }
            throw e
        } catch (e: Exception) {
            runCatching { pfd?.close() }
            null
        }
    }

    private class SafPartWriteSession(
        private val contentResolver: ContentResolver,
        private val docUri: Uri,
        private val pfd: ParcelFileDescriptor
    ) : PartWriteSession {

        private val output = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
        private var lastDocCheckAt = 0L

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            output.write(buffer, offset, length)
        }

        override fun flush() {
            output.flush()
        }

        override fun checkAliveAndIntegrity(expectedWrittenBytes: Long) {
            output.flush()
            val stat = runCatching { Os.fstat(pfd.fileDescriptor) }.getOrNull()
            if (stat != null) {
                if (stat.st_nlink <= 0L) {
                    throw ExternalFileTamperedException(deleted = true)
                }
                if (stat.st_size != expectedWrittenBytes) {
                    throw ExternalFileTamperedException(deleted = false)
                }
            }
            val now = System.currentTimeMillis()
            if (now - lastDocCheckAt >= DOC_EXISTENCE_CHECK_INTERVAL_MS) {
                lastDocCheckAt = now
                val exists = try {
                    SafDocumentHelper.documentExists(contentResolver, docUri)
                } catch (e: SecurityException) {
                    throw StoragePermissionOrUnavailableException(
                        StorageIssueReason.SAF_PERMISSION_REVOKED
                    )
                }
                if (!exists) {
                    throw ExternalFileTamperedException(deleted = true)
                }
            }
        }

        override fun close() {
            output.close()
        }
    }
}

/**
 * SAF child document metadata returned from a single directory listing query.
 */
internal data class SafChildEntry(
    val documentId: String,
    val displayName: String,
    val mimeType: String?,
    val size: Long,
    val lastModified: Long,
    val documentUri: Uri
) {
    val isDirectory: Boolean
        get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
}

/**
 * SAF `DocumentsContract` 游标与容量探测内部辅助工具.
 */
internal object SafDocumentHelper {

    private const val TAG = "SafDocumentHelper"
    private const val TEXT_READ_BUFFER_SIZE = 4 * 1024

    private val CHILD_PROJECTION = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE
    )

    private val CHILD_METADATA_PROJECTION = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )

    private val SNAPSHOT_PROJECTION = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        DocumentsContract.Document.COLUMN_FLAGS
    )

    fun buildRootDocUri(treeUri: Uri): Uri {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
    }

    fun queryDisplayName(contentResolver: ContentResolver, docUri: Uri): String? {
        return runCatching {
            contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    cursor.getString(0)
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    /** 查询文档标志位; 权限被撤回时显式透传 [SecurityException] 避免误判为目录缺失. */
    fun queryFlags(contentResolver: ContentResolver, docUri: Uri): Int? {
        return try {
            contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    cursor.getInt(0)
                } else {
                    null
                }
            }
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "queryFlags failed: $docUri", e)
            null
        }
    }

    /** 查询文档是否存在; 权限被撤回时显式透传 [SecurityException] 避免误判为外部删除. */
    fun documentExists(contentResolver: ContentResolver, docUri: Uri): Boolean {
        return try {
            contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null,
                null,
                null
            )?.use { cursor ->
                cursor.moveToFirst()
            } ?: false
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "documentExists failed: $docUri", e)
            false
        }
    }

    fun querySnapshot(contentResolver: ContentResolver, docUri: Uri): FileSnapshot {
        return try {
            contentResolver.query(
                docUri,
                SNAPSHOT_PROJECTION,
                null,
                null,
                null
            )?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    return FileSnapshot.MISSING
                }
                val sizeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val mtimeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else 0L
                val mtime = if (mtimeIndex >= 0 && !cursor.isNull(mtimeIndex)) cursor.getLong(mtimeIndex) else 0L
                FileSnapshot(
                    exists = true,
                    canRead = true,
                    length = size,
                    lastModified = mtime
                )
            } ?: FileSnapshot.MISSING
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "querySnapshot failed: $docUri", e)
            FileSnapshot.MISSING
        }
    }

    fun findChildByDisplayName(
        contentResolver: ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri,
        displayName: String,
        requiredMimeType: String? = null
    ): Uri? {
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        return runCatching {
            contentResolver.query(childrenUri, CHILD_PROJECTION, null, null, null)?.use { cursor ->
                val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    if (idIndex < 0 || nameIndex < 0) continue
                    val name = if (!cursor.isNull(nameIndex)) cursor.getString(nameIndex) else null
                    if (name != displayName) continue
                    if (requiredMimeType != null && mimeIndex >= 0) {
                        val mime = if (!cursor.isNull(mimeIndex)) cursor.getString(mimeIndex) else null
                        if (mime != requiredMimeType) continue
                    }
                    val docId = cursor.getString(idIndex) ?: continue
                    return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                }
                null
            }
        }.getOrNull()
    }

    fun findOrCreateSubDirectory(
        contentResolver: ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri,
        dirName: String
    ): Uri {
        val existing = findChildByDisplayName(
            contentResolver = contentResolver,
            treeUri = treeUri,
            parentDocUri = parentDocUri,
            displayName = dirName,
            requiredMimeType = DocumentsContract.Document.MIME_TYPE_DIR
        )
        if (existing != null) {
            return existing
        }
        return DocumentsContract.createDocument(
            contentResolver,
            parentDocUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            dirName
        ) ?: throw IOException("failed to create SAF subdirectory: $dirName")
    }

    fun listChildrenByPrefix(
        contentResolver: ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri,
        prefix: String
    ): List<Uri> {
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val matches = mutableListOf<Uri>()
        runCatching {
            contentResolver.query(childrenUri, CHILD_PROJECTION, null, null, null)?.use { cursor ->
                val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    if (idIndex < 0 || nameIndex < 0) continue
                    val name = if (!cursor.isNull(nameIndex)) cursor.getString(nameIndex) else null
                    if (name != null && name.startsWith(prefix)) {
                        val docId = cursor.getString(idIndex) ?: continue
                        matches.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, docId))
                    }
                }
            }
        }
        return matches
    }

    fun findFirstRegularFileChild(
        contentResolver: ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri
    ): Uri? {
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        return runCatching {
            contentResolver.query(childrenUri, CHILD_PROJECTION, null, null, null)?.use { cursor ->
                val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val mimeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    if (idIndex < 0) continue
                    val mime = if (mimeIndex >= 0 && !cursor.isNull(mimeIndex)) cursor.getString(mimeIndex) else null
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val docId = cursor.getString(idIndex) ?: continue
                    return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                }
                null
            }
        }.getOrNull()
    }

    fun queryAvailableBytesFromDocument(contentResolver: ContentResolver, docUri: Uri): Long {
        return runCatching {
            contentResolver.openFileDescriptor(docUri, "r")?.use { pfd ->
                val stat = Os.fstatvfs(pfd.fileDescriptor)
                val blockSize = if (stat.f_frsize > 0L) stat.f_frsize else stat.f_bsize
                if (stat.f_blocks > 0L && blockSize > 0L) {
                    stat.f_bavail * blockSize
                } else {
                    DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
                }
            } ?: DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES
        }.getOrDefault(DownloadSpacePolicy.UNKNOWN_AVAILABLE_BYTES)
    }

    /**
     * Lists direct child entries (both directories and files) with size and mtime in a single query.
     * Rethrows [SecurityException] so callers can surface permission loss instead of empty results.
     */
    fun listChildEntries(
        contentResolver: ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri
    ): List<SafChildEntry> {
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val entries = mutableListOf<SafChildEntry>()
        try {
            val cursor = contentResolver.query(
                childrenUri,
                CHILD_METADATA_PROJECTION,
                null,
                null,
                null
            ) ?: throw IOException("listChildEntries query returned null: $parentDocUri")
            cursor.use { c ->
                val idIndex = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIndex = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIndex = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val mtimeIndex = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                while (c.moveToNext()) {
                    if (idIndex < 0 || nameIndex < 0) continue
                    val docId = if (!c.isNull(idIndex)) c.getString(idIndex) else continue
                    val displayName = if (!c.isNull(nameIndex)) c.getString(nameIndex) else continue
                    val mimeType = if (mimeIndex >= 0 && !c.isNull(mimeIndex)) c.getString(mimeIndex) else null
                    val size = if (sizeIndex >= 0 && !c.isNull(sizeIndex)) c.getLong(sizeIndex) else 0L
                    val lastModified = if (mtimeIndex >= 0 && !c.isNull(mtimeIndex)) c.getLong(mtimeIndex) else 0L
                    entries.add(
                        SafChildEntry(
                            documentId = docId,
                            displayName = displayName,
                            mimeType = mimeType,
                            size = size,
                            lastModified = lastModified,
                            documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "listChildEntries failed: $parentDocUri", e)
            throw e
        }
        return entries
    }

    /**
     * Reads a small UTF-8 text document up to [maxBytes].
     * Enforces [maxBytes] both via [knownSize] and while streaming in case a provider reports 0.
     * Rethrows [SecurityException].
     */
    fun readSmallTextDocument(
        contentResolver: ContentResolver,
        docUri: Uri,
        knownSize: Long,
        maxBytes: Long
    ): String? {
        if (knownSize > maxBytes) return null
        return try {
            contentResolver.openInputStream(docUri)?.use { input ->
                val buffer = ByteArray(TEXT_READ_BUFFER_SIZE)
                val output = java.io.ByteArrayOutputStream()
                var totalRead = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    totalRead += read
                    if (totalRead > maxBytes) {
                        Log.w(TAG, "text document exceeds maxBytes=$maxBytes: $docUri")
                        return@use null
                    }
                    output.write(buffer, 0, read)
                }
                output.toByteArray().toString(Charsets.UTF_8)
            }
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "readSmallTextDocument failed: $docUri", e)
            null
        }
    }

    /**
     * Writes or replaces a small UTF-8 text document under [parentDocUri] without creating
     * duplicate `(1)` copies. Rethrows [SecurityException].
     */
    fun writeOrReplaceTextDocument(
        contentResolver: ContentResolver,
        treeUri: Uri,
        parentDocUri: Uri,
        displayName: String,
        mimeType: String,
        content: String
    ): Boolean {
        val bytes = content.toByteArray(Charsets.UTF_8)
        val existingUri = try {
            listChildEntries(contentResolver, treeUri, parentDocUri)
                .firstOrNull { !it.isDirectory && it.displayName == displayName }
                ?.documentUri
        } catch (e: SecurityException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "lookup existing SAF text doc failed, abort create: $displayName", e)
            return false
        }

        if (existingUri != null) {
            val overwrote = try {
                val output = contentResolver.openOutputStream(existingUri, "wt")
                    ?: throw IOException("openOutputStream returned null for $existingUri")
                output.use { stream ->
                    stream.write(bytes)
                    stream.flush()
                }
                true
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "overwrite existing SAF text doc failed, recreating: $displayName", e)
                runCatching { DocumentsContract.deleteDocument(contentResolver, existingUri) }
                false
            }
            if (overwrote) return true
        }

        val createdUri = DocumentsContract.createDocument(
            contentResolver,
            parentDocUri,
            mimeType,
            displayName
        ) ?: return false
        return try {
            val output = contentResolver.openOutputStream(createdUri, "w")
                ?: throw IOException("openOutputStream returned null for $createdUri")
            output.use { stream ->
                stream.write(bytes)
                stream.flush()
            }
            true
        } catch (e: SecurityException) {
            runCatching { DocumentsContract.deleteDocument(contentResolver, createdUri) }
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "write new SAF text doc failed: $displayName", e)
            runCatching { DocumentsContract.deleteDocument(contentResolver, createdUri) }
            false
        }
    }
}
