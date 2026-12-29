package me.sunzheng.mana.download.storage

import com.google.gson.Gson
import me.sunzheng.mana.download.model.DownloadStatus
import java.util.Locale
import java.util.UUID

/**
 * Pure Kotlin metadata schema persisted as `.mana-meta.json` inside each completed
 * `<episodeId>/` download folder (OQ-1B).
 *
 * Strictly zero `android.*` dependencies so JVM unit tests run directly.
 */
data class DownloadEpisodeMeta(
    val schemaVersion: Int = DownloadRecoveryPolicy.META_SCHEMA_VERSION,
    val episodeId: String = "",
    val bangumiId: String = "",
    val videoFileId: String? = null,
    val bangumiName: String? = null,
    val bangumiNameCn: String? = null,
    val episodeNo: Int = 0,
    val episodeName: String? = null,
    val episodeNameCn: String? = null,
    val coverUrl: String? = null,
    val sourceUrl: String? = null,
    val fileName: String? = null,
    val fileSize: Long = 0L,
    val completedAt: Long = 0L
)

/**
 * Snapshot of a child entry discovered under an `<episodeId>/` directory.
 */
data class CandidateFileEntry(
    val displayName: String,
    val location: String,
    val size: Long,
    val lastModified: Long,
    val isDirectory: Boolean = false,
    val canRead: Boolean = true
)

/**
 * Parsed `<videoFileId>.<ext>` name that passed strict UUID + video extension validation.
 */
data class ParsedMediaFileName(
    val videoFileId: UUID,
    val extension: String
)

/**
 * Verified completed video file discovered on disk/SAF.
 */
data class ScannedMediaFile(
    val episodeId: UUID,
    val videoFileId: UUID,
    val displayName: String,
    val location: String,
    val size: Long,
    val lastModified: Long,
    val storageRootUri: String?
)

/**
 * Full-storage scan entry pairing a verified completed media file with its optional sidecar meta.
 */
data class ScannedEpisodeEntry(
    val episodeId: UUID,
    val media: ScannedMediaFile,
    val meta: DownloadEpisodeMeta?
)

/**
 * Result of scanning the current storage directory.
 */
sealed interface StorageScanResult<out T> {
    data class Ready<out T>(val data: T) : StorageScanResult<T>
    data class Unavailable(val health: StorageHealth.Invalid) : StorageScanResult<Nothing>
}

/**
 * Structured outcome of one-tap full recovery from the current storage directory (OQ-1B).
 */
sealed interface DownloadRecoveryResult {
    data class Success(
        val recoveredCount: Int,
        val alreadyPresentCount: Int,
        val skippedWithoutMetaCount: Int,
        val failedCount: Int = 0
    ) : DownloadRecoveryResult

    data class StorageUnavailable(val health: StorageHealth.Invalid) : DownloadRecoveryResult

    data class Failed(val message: String?) : DownloadRecoveryResult
}

/**
 * Reconciliation decision between a discovered local completed video and existing Room task state.
 */
enum class RecoveryAction {
    ADOPT_AS_COMPLETED,
    RECOVER_FAILED_TO_COMPLETED,
    KEEP_EXISTING
}

/**
 * Pure Kotlin offline download recovery rules (architecture section 3.1.2 & 3.1.3).
 *
 * Strictly zero `android.*` dependencies:
 * - OQ-2aA: only completed videos are recovered; orphan `.part` files are ignored.
 * - OQ-2bA: strict `<videoFileId>.<ext>` matching against [VIDEO_EXTENSIONS].
 * - Sidecar `.mana-meta.json` validation enforces `schemaVersion >= 1`, `episodeId == dirName`,
 *   and valid UUID `bangumiId`; malformed JSON safely returns `null`.
 */
object DownloadRecoveryPolicy {

    const val META_FILE_NAME = ".mana-meta.json"
    const val META_MIME_TYPE = "application/json"
    const val META_SCHEMA_VERSION = 1
    const val MAX_META_FILE_BYTES = 65_536L

    val VIDEO_EXTENSIONS: Set<String> = setOf(
        "mp4", "mkv", "webm", "m4v", "mov", "ts", "flv", "avi"
    )

    private val gson = Gson()

    private val candidateComparator: Comparator<Pair<CandidateFileEntry, ParsedMediaFileName>> =
        compareByDescending<Pair<CandidateFileEntry, ParsedMediaFileName>> { it.first.lastModified }
            .thenByDescending { it.first.size }
            .thenBy { it.first.displayName }

    /**
     * Parses a strict canonical UUID directory name; rejects hidden entries (`.trash-*`, etc.).
     */
    fun parseUuidDirName(name: String?): UUID? {
        if (name.isNullOrBlank() || name.startsWith(".")) return null
        return parseCanonicalUuid(name)
    }

    /**
     * Parses a strict `<UUID>.<videoExt>` filename.
     * Excludes dotfiles (including `.mana-meta.json`), `.part`, subtitles, images, and multi-dot names.
     */
    fun parseMediaFileName(displayName: String?): ParsedMediaFileName? {
        if (displayName.isNullOrBlank()) return null
        if (displayName.startsWith(".") || displayName.contains('/') || displayName.contains('\\')) {
            return null
        }
        val dotIndex = displayName.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex >= displayName.lastIndex) return null
        val stem = displayName.substring(0, dotIndex)
        if (stem.contains('.')) return null
        val extension = displayName.substring(dotIndex + 1).lowercase(Locale.ROOT)
        if (extension !in VIDEO_EXTENSIONS) return null
        val videoFileId = parseCanonicalUuid(stem) ?: return null
        return ParsedMediaFileName(videoFileId = videoFileId, extension = extension)
    }

    /**
     * Selects the best completed candidate video file inside `<episodeId>/`:
     * 1. Excludes directories, unreadable entries, 0-byte files, hidden files, `.part`, non-video files.
     * 2. Prefers candidates matching [knownVideoFileIds].
     * 3. Tie-breaks deterministically by `lastModified DESC`, `size DESC`, `displayName ASC`.
     */
    fun selectCompletedCandidate(
        episodeId: UUID,
        candidates: List<CandidateFileEntry>,
        knownVideoFileIds: Set<UUID> = emptySet(),
        storageRootUri: String? = null
    ): ScannedMediaFile? {
        val valid = candidates.mapNotNull { entry ->
            if (entry.isDirectory || !entry.canRead || entry.size <= 0L) return@mapNotNull null
            val parsed = parseMediaFileName(entry.displayName) ?: return@mapNotNull null
            entry to parsed
        }
        if (valid.isEmpty()) return null

        val preferred = if (knownVideoFileIds.isNotEmpty()) {
            valid.filter { it.second.videoFileId in knownVideoFileIds }
        } else {
            emptyList()
        }
        val pool = preferred.ifEmpty { valid }
        val (bestEntry, bestParsed) = pool.minWithOrNull(candidateComparator) ?: return null
        return ScannedMediaFile(
            episodeId = episodeId,
            videoFileId = bestParsed.videoFileId,
            displayName = bestEntry.displayName,
            location = bestEntry.location,
            size = bestEntry.size,
            lastModified = bestEntry.lastModified,
            storageRootUri = storageRootUri
        )
    }

    /**
     * Decides how to reconcile a verified local completed video against existing Room task state.
     */
    fun decideRecoveryAction(
        existingStatusCode: Int?,
        isActiveOrRemoving: Boolean
    ): RecoveryAction {
        if (isActiveOrRemoving) {
            return RecoveryAction.KEEP_EXISTING
        }
        if (existingStatusCode == null) {
            return RecoveryAction.ADOPT_AS_COMPLETED
        }
        return when (DownloadStatus.fromCode(existingStatusCode)) {
            DownloadStatus.NOT_STARTED -> RecoveryAction.ADOPT_AS_COMPLETED
            DownloadStatus.FAILED -> RecoveryAction.RECOVER_FAILED_TO_COMPLETED
            DownloadStatus.COMPLETED,
            DownloadStatus.PENDING,
            DownloadStatus.DOWNLOADING,
            DownloadStatus.PAUSED -> RecoveryAction.KEEP_EXISTING
        }
    }

    /**
     * Returns true if [sizeBytes] is within the safe sidecar size budget (`1..65536`).
     */
    fun isMetaSizeWithinLimit(sizeBytes: Long): Boolean = sizeBytes in 1L..MAX_META_FILE_BYTES

    /**
     * Serializes a [DownloadEpisodeMeta] payload to JSON for `.mana-meta.json`.
     */
    fun encodeEpisodeMeta(meta: DownloadEpisodeMeta): String = gson.toJson(meta)

    /**
     * Parses and validates `.mana-meta.json` content against [expectedEpisodeId].
     * Returns `null` on malformed JSON, unsupported schema, mismatched `episodeId`, or invalid `bangumiId`.
     */
    fun parseEpisodeMeta(rawJson: String?, expectedEpisodeId: UUID): DownloadEpisodeMeta? {
        if (rawJson.isNullOrBlank()) return null
        val parsed = try {
            gson.fromJson(rawJson, DownloadEpisodeMeta::class.java)
        } catch (_: Exception) {
            return null
        } ?: return null

        if (parsed.schemaVersion < META_SCHEMA_VERSION) return null
        val parsedEpisodeId = parseCanonicalUuid(parsed.episodeId) ?: return null
        if (parsedEpisodeId != expectedEpisodeId) return null
        val parsedBangumiId = parseCanonicalUuid(parsed.bangumiId) ?: return null
        val normalizedVideoFileId = parsed.videoFileId
            ?.takeIf { it.isNotBlank() }
            ?.let { parseCanonicalUuid(it)?.toString() }

        return parsed.copy(
            episodeId = parsedEpisodeId.toString(),
            bangumiId = parsedBangumiId.toString(),
            videoFileId = normalizedVideoFileId,
            fileSize = parsed.fileSize.coerceAtLeast(0L),
            completedAt = parsed.completedAt.coerceAtLeast(0L)
        )
    }

    /**
     * Extracts a valid canonical UUID from [value], or returns `null` if invalid or non-canonical.
     */
    fun parseCanonicalUuid(value: String?): UUID? {
        if (value.isNullOrBlank() || value.length != 36) return null
        val uuid = try {
            UUID.fromString(value)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return if (uuid.toString().equals(value, ignoreCase = true)) uuid else null
    }
}
