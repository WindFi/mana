package me.sunzheng.mana.core.net.v2.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.google.gson.Gson
import me.sunzheng.mana.core.CoverImage
import me.sunzheng.mana.download.db.DownloadDao
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressDao
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.UUID

@Database(
    entities = [
        BangumiEntity::class,
        FavriouteEntity::class,
        WatchProgressEntity::class,
        EpisodeEntity::class,
        VideoFileEntity::class,
        RelationOnAir::class,
        DownloadTaskEntity::class,
        BangumiFtsEntity::class,
        BangumiSearchMetaEntity::class,
        PendingWatchProgressEntity::class
    ],
    version = 11,
    exportSchema = false
)
@TypeConverters(UUIDTypeConvert::class, CovertImageConvert::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun bangumiDao(): BangumiDao
    abstract fun favriouteDao(): FavirouteDao
    abstract fun episodeDao(): EpisodeDao
    abstract fun watchProgressDao(): WatchProgressDao
    abstract fun onAirDao(): OnAirDao
    abstract fun videoFileDao(): VideoFileDao
    abstract fun downloadDao(): DownloadDao
    abstract fun bangumiFtsDao(): BangumiFtsDao
    abstract fun pendingWatchProgressDao(): PendingWatchProgressDao
}


class UUIDTypeConvert() {
    @TypeConverter
    fun fromUUID(uuid: UUID?) = uuid?.toString()

    @TypeConverter
    fun uuidFromString(uuid: String?) = uuid?.let { UUID.fromString(it) }
}

class CovertImageConvert() {
    @TypeConverter
    fun fromObject(obj: CoverImage?) = Gson().toJson(obj)

    @TypeConverter
    fun objFromString(json: String?) =
        json?.let { Gson().fromJson(it, CoverImage::class.java) }
}

object DateConvert {
    @TypeConverter
    fun fromDate(date: Date) = date.time

    @TypeConverter
    fun dateFromLong(str: Long) = str.let {
        SimpleDateFormat("yyyy-MM-dd").format(Date(str))
    }
}