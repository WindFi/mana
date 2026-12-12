package me.sunzheng.mana.core.net.v2.database

import androidx.room.*
import me.sunzheng.mana.core.CoverImage
import java.util.*

@Dao
interface BangumiDao {

    @Query("SELECT * FROM bangumi WHERE name LIKE :word OR nameCn LIKE '%'||:word||'%' OR summary LIKE '%'||:word||'%' ORDER BY airDate DESC LIMIT :maxLimit OFFSET :offset")
    fun query(word: String, maxLimit: Int = 30, offset: Int = 0): List<BangumiEntity>

    @Query(
        "SELECT * FROM bangumi WHERE " +
            "name LIKE '%'||:escapedWord||'%' ESCAPE '\\' OR " +
            "nameCn LIKE '%'||:escapedWord||'%' ESCAPE '\\' OR " +
            "summary LIKE '%'||:escapedWord||'%' ESCAPE '\\' " +
            "ORDER BY airDate DESC LIMIT :limit"
    )
    fun searchByLike(escapedWord: String, limit: Int = 200): List<BangumiEntity>

    @Query("SELECT * FROM bangumi ORDER BY id ASC LIMIT :limit OFFSET :offset")
    fun queryBatch(limit: Int, offset: Int): List<BangumiEntity>

    @Query("SELECT * FROM bangumi WHERE id IN (:ids)")
    fun queryByIds(ids: List<UUID>): List<BangumiEntity>

    @Query("SELECT COUNT(*) FROM bangumi")
    fun countAll(): Int

    @Query("SELECT * FROM bangumi WHERE type = :type")
    fun queryList(type: Int = 2): List<BangumiEntity>

    @Query("SELECT * FROM bangumi WHERE id = :id")
    fun queryById(id: UUID): BangumiEntity

    @Update
    fun update(vararg model: BangumiEntity)

    @Delete
    fun delete(vararg model: BangumiEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(vararg model: BangumiEntity): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIgnore(entity: BangumiEntity): Long

    @Query(
        "UPDATE bangumi SET bgmId = :bgmId, name = :name, nameCn = :nameCn, " +
            "summary = :summary, image = :image, cover = :cover, cover_color = :coverColor, " +
            "type = :type, airDate = :airDate, airWeekday = :airWeekday, coverImage = :coverImage " +
            "WHERE id = :id"
    )
    fun updateSummaryFields(
        id: UUID,
        bgmId: Int,
        name: String?,
        nameCn: String?,
        summary: String?,
        image: String?,
        cover: String?,
        coverColor: String?,
        type: Int,
        airDate: String?,
        airWeekday: Long,
        coverImage: CoverImage?,
    ): Int

    @Transaction
    fun upsertSummaryFields(entities: List<BangumiEntity>) {
        for (entity in entities) {
            val insertedRowId = insertIgnore(entity)
            if (insertedRowId == -1L) {
                updateSummaryFields(
                    id = entity.id,
                    bgmId = entity.bgmId,
                    name = entity.name,
                    nameCn = entity.nameCn,
                    summary = entity.summary,
                    image = entity.image,
                    cover = entity.cover,
                    coverColor = entity.cover_color,
                    type = entity.type,
                    airDate = entity.airDate,
                    airWeekday = entity.airWeekday,
                    coverImage = entity.coverImage,
                )
            }
        }
    }
}

@Dao
interface FavirouteDao {

    @Transaction
    @Query("SELECT * FROM favorite WHERE status = :status AND userName = :userName")
    fun queryList(status: Int, userName: String): List<BangumiAndFavorites>

    @Transaction
    @Query("SELECT * FROM favorite WHERE favorite.status = :status AND userName = :userName ORDER BY favorite_update_time DESC")
    fun queryBangumiList(
        status: Int,
        userName: String
    ): List<BangumiAndFavorites>

    @Transaction
    @Query("SELECT * FROm favorite WHERE favorite.status != :status AND userName = :userName ORDER BY favorite_update_time DESC")
    fun queryBangumiListAll(
        status: Int,
        userName: String
    ): List<BangumiAndFavorites>

    @Transaction
    @Query("SELECT * FROM favorite WHERE bangumiId=:bangumiId AND userName = :userName")
    fun queryByBangumiId(bangumiId: UUID, userName: String): BangumiAndFavorites?

    @Update
    fun update(vararg model: FavriouteEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(vararg model: FavriouteEntity)

    @Delete
    fun delete(vararg model: FavriouteEntity)

}

@Dao
interface EpisodeDao {
    @Transaction
    @SuppressWarnings(RoomWarnings.CURSOR_MISMATCH)
    @Query("SELECT *,episode.bangumiId=:bangumiId FROM episode LEFT JOIN  watchprogress ON episode.id = watchprogress.episodeId WHERE episode.bangumiId = :bangumiId AND status = :status AND (userName = :userName OR userName isnull) ORDER BY updateTime DESC")
    fun queryListByBangumiId(
        bangumiId: UUID,
        status: Int,
        userName: String
    ): List<EpisodeAndWatchprogress>

    @Query("SELECT * FROM episode WHERE id = :id")
    fun queryById(id: UUID): EpisodeEntity?

    @Update
    fun update(vararg model: EpisodeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(vararg model: EpisodeEntity)

    @Delete
    fun delete(vararg model: EpisodeEntity)
}

@Dao
interface VideoFileDao {
    @Query("SELECT * FROM videofile WHERE id = :id ")
    fun queryById(id: UUID): VideoFileEntity?

    @Query("SELECT * FROM videofile WHERE bangumiId = :bangumiId")
    fun queryListByBangumiId(bangumiId: UUID): List<VideoFileEntity>?

    @Query("SELECT * FROM videofile WHERE episodeId = :episodeId ")
    fun queryByEpisodeId(episodeId: UUID): List<VideoFileEntity>?

    @Update
    fun update(vararg model: VideoFileEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(vararg model: VideoFileEntity)

    @Delete
    fun delete(vararg model: VideoFileEntity)
}

@Dao
interface WatchProgressDao {
    @Query("SELECT * FROM watchprogress WHERE rid = :id ")
    fun queryById(id: UUID): WatchProgressEntity?

    @Query("SELECT * FROM watchprogress WHERE bangumiId = :bangumiId AND userName = :userName")
    fun queryListByBangumiId(bangumiId: UUID, userName: String): List<WatchProgressEntity>?

    //    @SuppressWarnings
    @Query("SELECT * FROM watchprogress WHERE episodeId = :episodeId AND userName = :userName ORDER BY lastWatchTime DESC")
    fun queryByEpisodeId(episodeId: UUID, userName: String): WatchProgressEntity?

    @Update
    fun update(vararg model: WatchProgressEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(vararg model: WatchProgressEntity)

    @Delete
    fun delete(vararg model: WatchProgressEntity)
}

@Dao
interface OnAirDao {
    @RewriteQueriesToDropUnusedColumns
    @Query("SELECT * FROM onair, bangumi WHERE onair.bangumiId = bangumi.id  AND bangumi.type = :type")
    fun queryList(type: Int): List<BangumiEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(vararg model: RelationOnAir)

    @Query("delete FROM onair")
    fun deleteAll()
}