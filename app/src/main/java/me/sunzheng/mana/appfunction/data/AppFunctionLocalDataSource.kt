package me.sunzheng.mana.appfunction.data

import com.google.gson.Gson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import me.sunzheng.mana.appfunction.di.AppFunctionIoDispatcher
import me.sunzheng.mana.appfunction.domain.AppFunctionPolicies
import me.sunzheng.mana.core.net.v2.SearchResult
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.EpisodeAndWatchprogress
import me.sunzheng.mana.core.net.v2.database.EpisodeEntity
import me.sunzheng.mana.core.net.v2.database.FavriouteEntity
import me.sunzheng.mana.core.net.v2.database.RelationOnAir
import me.sunzheng.mana.core.net.v2.database.WatchProgressEntity
import me.sunzheng.mana.core.net.v2.wrappers.AirWrapper
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.home.bangumi.wrapper.BangumiDetailWrapper
import me.sunzheng.mana.home.mybangumi.wrapper.FavoriteWrapper
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local Room cache access abstraction for AppFunction read-only queries and write-backs.
 *
 * AppFunction 本地 Room 缓存读写抽象，封装既有 DAO 并保持可空安全。
 */
interface AppFunctionLocalDataSource {

    suspend fun saveAndMapSearchResult(
        result: SearchResult,
        userName: String,
    ): BangumiSearchData

    suspend fun querySearchCache(
        query: String,
        page: Int,
        count: Int,
        userName: String,
    ): BangumiSearchData

    suspend fun saveAndMapOnAir(
        wrapper: AirWrapper,
        type: Int,
        userName: String,
    ): List<BangumiRecord>

    suspend fun queryOnAirCache(
        type: Int,
        userName: String,
    ): List<BangumiRecord>

    suspend fun saveAndMapFavorites(
        wrapper: FavoriteWrapper,
        status: Int,
        userName: String,
    ): List<BangumiRecord>

    suspend fun queryFavoritesCache(
        status: Int,
        userName: String,
    ): List<BangumiRecord>

    suspend fun saveAndMapBangumiDetail(
        bangumiId: UUID,
        wrapper: BangumiDetailWrapper,
        userName: String,
    ): BangumiDetailData?

    suspend fun queryBangumiDetailCache(
        bangumiId: UUID,
        userName: String,
    ): BangumiDetailData?

    suspend fun findCachedBangumi(bangumiId: UUID): BangumiEntity?

    suspend fun queryDownloadTasks(bangumiId: UUID?): List<DownloadTaskEntity>
}

@Singleton
internal class RoomAppFunctionLocalDataSource @Inject constructor(
    private val database: AppDatabase,
    @param:AppFunctionIoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : AppFunctionLocalDataSource {

    private val gson = Gson()

    override suspend fun saveAndMapSearchResult(
        result: SearchResult,
        userName: String,
    ): BangumiSearchData = withContext(ioDispatcher) {
        val bangumiDao = database.bangumiDao()
        val favoriteDao = database.favriouteDao()
        val items = result.data.orEmpty()
        val mapped = items.map { model ->
            val entity = gson.fromJson(gson.toJson(model), BangumiEntity::class.java)
            bangumiDao.insert(entity)
            upsertFavorite(
                favoriteDao = favoriteDao,
                bangumiId = entity.id,
                status = model.favoriteStatus,
                userName = userName,
                unwatchedCount = model.unwatched_count,
                favoriteUpdateTime = null,
            )
            BangumiRecord(
                entity = entity,
                favoriteStatus = model.favoriteStatus,
                unwatchedCount = model.unwatched_count,
            )
        }
        BangumiSearchData(total = result.total.coerceAtLeast(mapped.size), items = mapped)
    }

    override suspend fun querySearchCache(
        query: String,
        page: Int,
        count: Int,
        userName: String,
    ): BangumiSearchData = withContext(ioDispatcher) {
        val offset = (page - 1) * count
        // BangumiDao.query uses `name LIKE :word`, so callers must wrap wildcards explicitly.
        val entities = database.bangumiDao().query(
            word = "%$query%",
            maxLimit = count,
            offset = offset,
        )
        val favoriteDao = database.favriouteDao()
        val mapped = entities.map { entity ->
            val fav = favoriteDao.queryByBangumiId(entity.id, userName)?.state
            BangumiRecord(
                entity = entity,
                favoriteStatus = fav?.status ?: 0,
                unwatchedCount = fav?.unwatched_count ?: 0,
            )
        }
        val estimatedTotal = if (mapped.size < count) {
            offset + mapped.size
        } else {
            offset + mapped.size + 1
        }
        BangumiSearchData(total = estimatedTotal, items = mapped)
    }

    override suspend fun saveAndMapOnAir(
        wrapper: AirWrapper,
        type: Int,
        userName: String,
    ): List<BangumiRecord> = withContext(ioDispatcher) {
        val bangumiDao = database.bangumiDao()
        val favoriteDao = database.favriouteDao()
        val onAirDao = database.onAirDao()
        val items = wrapper.data.orEmpty()
        val mapped = items.map { model ->
            val entity = gson.fromJson(gson.toJson(model), BangumiEntity::class.java)
            bangumiDao.insert(entity)
            upsertFavorite(
                favoriteDao = favoriteDao,
                bangumiId = entity.id,
                status = model.favoriteStatus,
                userName = userName,
                unwatchedCount = model.unwatched_count,
                favoriteUpdateTime = null,
            )
            BangumiRecord(
                entity = entity,
                favoriteStatus = model.favoriteStatus,
                unwatchedCount = model.unwatched_count,
            )
        }
        if (mapped.isNotEmpty()) {
            // Avoid wipe across anime (type=2) and drama (type=6) caches.
            onAirDao.insert(*mapped.map { RelationOnAir(it.entity.id) }.toTypedArray())
        }
        mapped
    }

    override suspend fun queryOnAirCache(
        type: Int,
        userName: String,
    ): List<BangumiRecord> = withContext(ioDispatcher) {
        val favoriteDao = database.favriouteDao()
        database.onAirDao().queryList(type).map { entity ->
            val fav = favoriteDao.queryByBangumiId(entity.id, userName)?.state
            BangumiRecord(
                entity = entity,
                favoriteStatus = fav?.status ?: 0,
                unwatchedCount = fav?.unwatched_count ?: 0,
            )
        }
    }

    override suspend fun saveAndMapFavorites(
        wrapper: FavoriteWrapper,
        status: Int,
        userName: String,
    ): List<BangumiRecord> = withContext(ioDispatcher) {
        val bangumiDao = database.bangumiDao()
        val favoriteDao = database.favriouteDao()
        val items = wrapper.data.orEmpty()
        items.mapNotNull { model ->
            val entity = gson.fromJson(gson.toJson(model), BangumiEntity::class.java)
                ?: return@mapNotNull null
            bangumiDao.insert(entity)
            upsertFavorite(
                favoriteDao = favoriteDao,
                bangumiId = entity.id,
                status = model.favoriteStatus,
                userName = userName,
                unwatchedCount = model.unwatched_count,
                favoriteUpdateTime = model.favoriteUpdateTime,
            )
            BangumiRecord(
                entity = entity,
                favoriteStatus = model.favoriteStatus,
                unwatchedCount = model.unwatched_count,
            )
        }
    }

    override suspend fun queryFavoritesCache(
        status: Int,
        userName: String,
    ): List<BangumiRecord> = withContext(ioDispatcher) {
        val favoriteDao = database.favriouteDao()
        val rows = if (status == 0) {
            favoriteDao.queryBangumiListAll(0, userName)
        } else {
            favoriteDao.queryBangumiList(status, userName)
        }
        rows.map { row ->
            BangumiRecord(
                entity = row.entity,
                favoriteStatus = row.state.status,
                unwatchedCount = row.state.unwatched_count,
            )
        }
    }

    override suspend fun saveAndMapBangumiDetail(
        bangumiId: UUID,
        wrapper: BangumiDetailWrapper,
        userName: String,
    ): BangumiDetailData? = withContext(ioDispatcher) {
        val details = wrapper.bangumiDetails ?: return@withContext null
        val bangumiDao = database.bangumiDao()
        val favoriteDao = database.favriouteDao()
        val episodeDao = database.episodeDao()
        val watchProgressDao = database.watchProgressDao()

        val entity = gson.fromJson(gson.toJson(details), BangumiEntity::class.java)
            ?: return@withContext null
        bangumiDao.insert(entity)
        upsertFavorite(
            favoriteDao = favoriteDao,
            bangumiId = bangumiId,
            status = details.favoriteStatus,
            userName = userName,
            unwatchedCount = details.unwatched_count,
            favoriteUpdateTime = details.favoriteUpdateTime,
        )

        val episodeRows = details.episodes.orEmpty().mapNotNull { ep ->
            val episodeEntity = gson.fromJson(gson.toJson(ep), EpisodeEntity::class.java)
                ?: return@mapNotNull null
            episodeDao.insert(episodeEntity)

            val mappedProgress = ep.watchProgress?.let { wp ->
                gson.fromJson(gson.toJson(wp), WatchProgressEntity::class.java)
            }
            val existingProgress = watchProgressDao.queryByEpisodeId(episodeEntity.id, userName)
            val finalProgress = mappedProgress?.let { incoming ->
                incoming.userName = userName
                if (existingProgress != null) {
                    incoming.id = existingProgress.id
                    if (!incoming.isFinised && existingProgress.isFinised) {
                        incoming.isFinised = true
                    }
                }
                runCatching { watchProgressDao.insert(incoming) }
                incoming
            } ?: existingProgress

            EpisodeAndWatchprogress(
                episodeEntity = episodeEntity,
                watchProgress = finalProgress,
            )
        }

        val downloadMap = database.downloadDao()
            .queryByBangumiId(bangumiId)
            .associateBy { it.episodeId }

        BangumiDetailData(
            entity = entity,
            favoriteStatus = details.favoriteStatus,
            unwatchedCount = details.unwatched_count,
            episodes = episodeRows,
            downloadTasksByEpisodeId = downloadMap,
        )
    }

    override suspend fun queryBangumiDetailCache(
        bangumiId: UUID,
        userName: String,
    ): BangumiDetailData? = withContext(ioDispatcher) {
        val entity = queryBangumiByIdSafely(bangumiId) ?: return@withContext null
        val fav = database.favriouteDao().queryByBangumiId(bangumiId, userName)?.state
        val episodeRows = database.episodeDao().queryListByBangumiId(
            bangumiId = bangumiId,
            status = AppFunctionPolicies.EPISODE_STATUS_AIRED.toInt(),
            userName = userName,
        )
        val downloadMap = database.downloadDao()
            .queryByBangumiId(bangumiId)
            .associateBy { it.episodeId }
        BangumiDetailData(
            entity = entity,
            favoriteStatus = fav?.status ?: 0,
            unwatchedCount = fav?.unwatched_count ?: 0,
            episodes = episodeRows,
            downloadTasksByEpisodeId = downloadMap,
        )
    }

    override suspend fun findCachedBangumi(bangumiId: UUID): BangumiEntity? =
        withContext(ioDispatcher) { queryBangumiByIdSafely(bangumiId) }

    override suspend fun queryDownloadTasks(bangumiId: UUID?): List<DownloadTaskEntity> =
        withContext(ioDispatcher) {
            val downloadDao = database.downloadDao()
            if (bangumiId != null) {
                downloadDao.queryByBangumiId(bangumiId).sortedByDescending { it.updatedAt }
            } else {
                downloadDao.queryAll()
            }
        }

    /**
     * `BangumiDao.queryById` declares a non-null Kotlin return type in `7db49ea`,
     * but Room returns `null` at runtime when no row matches.
     */
    @Suppress("UNNECESSARY_SAFE_CALL", "CAST_NEVER_SUCCEEDS")
    private fun queryBangumiByIdSafely(id: UUID): BangumiEntity? =
        runCatching {
            val result: BangumiEntity? = database.bangumiDao().queryById(id)
            result
        }.getOrNull()

    private fun upsertFavorite(
        favoriteDao: me.sunzheng.mana.core.net.v2.database.FavirouteDao,
        bangumiId: UUID,
        status: Int,
        userName: String,
        unwatchedCount: Int,
        favoriteUpdateTime: Long?,
    ) {
        val existing = favoriteDao.queryByBangumiId(bangumiId, userName)?.state
        val entity = if (existing != null) {
            existing.status = status
            existing.unwatched_count = unwatchedCount
            if (favoriteUpdateTime != null) {
                existing.favoriteUpdateTime = favoriteUpdateTime
            }
            existing
        } else {
            FavriouteEntity(
                bangumiId = bangumiId,
                status = status,
                userName = userName,
                unwatched_count = unwatchedCount,
                favoriteUpdateTime = favoriteUpdateTime ?: 0L,
            )
        }
        favoriteDao.insert(entity)
    }
}
