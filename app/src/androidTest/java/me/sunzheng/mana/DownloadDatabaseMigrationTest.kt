package me.sunzheng.mana

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.core.net.v2.di.MIGRATION_7_8
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * T8 / AC-T1: `MIGRATION_7_8` 的 SQL 契约, 无损性与 Room schema 一致性.
 *
 * 工程未导出 Room schema(`exportSchema = false`), 因此这里:
 * 1. 用 **真实 v7 建表 SQL**(Room 为 6 张既有表生成的原文)构造一个 v7 数据库并写入种子数据;
 * 2. 用真实 [AppDatabase](v8, **不加** `fallbackToDestructiveMigration`)打开它, 触发
 *    `MIGRATION_7_8` 以及 Room 的**全量 schema 校验**(7 张表逐列比对, 偏差会直接抛
 *    "Migration didn't properly handle ...");
 * 3. 断言既有 6 张表数据零丢失, `download_task` 新表可写且索引齐全.
 *
 * 这样既能发现 `MIGRATION_7_8` 与 Room 期望 schema 的偏差, 也能证明迁移不是"重建数据库".
 */
@RunWith(AndroidJUnit4::class)
class DownloadDatabaseMigrationTest {

    private companion object {
        const val DB_NAME = "mana-migration-7-8-test.db"

        /** 真实 v7 建表 SQL(v7 -> v8 只新增 `download_task`, 既有表结构未变). */
        val V7_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `bangumi` (`id` TEXT NOT NULL, `bgmId` INTEGER NOT NULL, `name` TEXT, `nameCn` TEXT, `summary` TEXT, `image` TEXT, `cover` TEXT, `cover_color` TEXT, `createTime` INTEGER NOT NULL, `updateTime` INTEGER NOT NULL, `epsNoOffset` INTEGER NOT NULL, `bangumiMoe` TEXT, `libykSo` TEXT, `dmhy` TEXT, `type` INTEGER NOT NULL, `airDate` TEXT, `airWeekday` INTEGER NOT NULL, `deleteMark` INTEGER NOT NULL, `acgRip` TEXT, `rss` TEXT, `epsRegex` TEXT, `eps` INTEGER NOT NULL, `status` INTEGER NOT NULL, `coverImage` TEXT, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `favorite` (`bangumiId` TEXT NOT NULL, `status` INTEGER NOT NULL, `userName` TEXT NOT NULL, `unwatched_count` INTEGER NOT NULL, `favorite_update_time` INTEGER NOT NULL COLLATE BINARY DEFAULT 0, `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, FOREIGN KEY(`bangumiId`) REFERENCES `bangumi`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            "CREATE INDEX IF NOT EXISTS `index_favorite_bangumiId` ON `favorite` (`bangumiId`)",
            "CREATE TABLE IF NOT EXISTS `watchprogress` (`rid` TEXT NOT NULL, `userId` TEXT, `userName` TEXT, `lastWatchPosition` REAL NOT NULL, `bangumiId` TEXT, `watchStatus` INTEGER NOT NULL, `episodeId` TEXT, `percentage` REAL NOT NULL, `lastWatchTime` REAL NOT NULL, `isFinised` INTEGER NOT NULL, PRIMARY KEY(`rid`), FOREIGN KEY(`episodeId`) REFERENCES `episode`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION , FOREIGN KEY(`bangumiId`) REFERENCES `bangumi`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            "CREATE INDEX IF NOT EXISTS `index_watchprogress_episodeId` ON `watchprogress` (`episodeId`)",
            "CREATE INDEX IF NOT EXISTS `index_watchprogress_bangumiId` ON `watchprogress` (`bangumiId`)",
            "CREATE TABLE IF NOT EXISTS `episode` (`id` TEXT NOT NULL, `status` INTEGER NOT NULL, `episodeNo` INTEGER NOT NULL, `updateTime` INTEGER NOT NULL, `name` TEXT, `bgmEpsId` INTEGER NOT NULL, `bangumiId` TEXT, `airdate` TEXT, `nameCn` TEXT, `thumbnail` TEXT, `thumbnailColor` TEXT, `createTime` INTEGER NOT NULL, `duration` TEXT, `thumbnailImage` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`bangumiId`) REFERENCES `bangumi`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            "CREATE INDEX IF NOT EXISTS `index_episode_bangumiId` ON `episode` (`bangumiId`)",
            "CREATE TABLE IF NOT EXISTS `videofile` (`id` TEXT NOT NULL, `status` INTEGER NOT NULL, `torrentId` TEXT, `url` TEXT, `filePath` TEXT, `fileName` TEXT, `resolutionW` INTEGER NOT NULL, `downloadUrl` TEXT, `episodeId` TEXT, `resolutionH` INTEGER NOT NULL, `bangumiId` TEXT, `duration` INTEGER NOT NULL, `label` TEXT, PRIMARY KEY(`id`), FOREIGN KEY(`episodeId`) REFERENCES `episode`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION , FOREIGN KEY(`bangumiId`) REFERENCES `bangumi`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            "CREATE INDEX IF NOT EXISTS `index_videofile_episodeId` ON `videofile` (`episodeId`)",
            "CREATE INDEX IF NOT EXISTS `index_videofile_bangumiId` ON `videofile` (`bangumiId`)",
            "CREATE TABLE IF NOT EXISTS `OnAir` (`bangumiId` TEXT NOT NULL, PRIMARY KEY(`bangumiId`), FOREIGN KEY(`bangumiId`) REFERENCES `bangumi`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            "CREATE INDEX IF NOT EXISTS `index_OnAir_bangumiId` ON `OnAir` (`bangumiId`)",
        )

        /** 覆盖 6 张既有表的种子数据, 迁移后必须逐条仍在. */
        val V7_SEED = listOf(
            "INSERT INTO bangumi (id, bgmId, name, createTime, updateTime, epsNoOffset, type, airWeekday, deleteMark, eps, status) VALUES ('b1', 101, 'existing-bangumi', 1, 1, 0, 2, 1, 0, 12, 2)",
            "INSERT INTO episode (id, status, episodeNo, updateTime, bgmEpsId, bangumiId, createTime) VALUES ('e1', 2, 3, 1, 11, 'b1', 1)",
            "INSERT INTO favorite (bangumiId, status, userName, unwatched_count, favorite_update_time) VALUES ('b1', 3, 'tester', 2, 777)",
            "INSERT INTO videofile (id, status, resolutionW, resolutionH, duration, episodeId, bangumiId, url, downloadUrl) VALUES ('v1', 2, 1920, 1080, 0, 'e1', 'b1', '/media/e1.mp4', '/media/e1-download.mp4')",
            "INSERT INTO watchprogress (rid, userName, lastWatchPosition, bangumiId, watchStatus, episodeId, percentage, lastWatchTime, isFinised) VALUES ('w1', 'tester', 12.5, 'b1', 0, 'e1', 0.25, 1.5, 0)",
            "INSERT INTO OnAir (bangumiId) VALUES ('b1')",
        )
    }

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        createV7Database()
    }

    @After
    fun tearDown() {
        context.deleteDatabase(DB_NAME)
    }

    @Test
    fun migration7To8KeepsExistingDataAndMatchesRoomSchema() {
        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .addMigrations(MIGRATION_7_8)
            .allowMainThreadQueries()
            .build()
        try {
            // 打开即执行迁移 + Room schema 校验(不匹配会抛异常, 测试直接失败).
            val sqlite = database.openHelper.writableDatabase
            assertEquals(8, sqlite.version)

            // 1. 既有数据零丢失
            assertEquals("existing-bangumi", queryString(sqlite, "SELECT name FROM bangumi WHERE id = 'b1'"))
            assertEquals("777", queryString(sqlite, "SELECT favorite_update_time FROM favorite WHERE bangumiId = 'b1'"))
            assertEquals("tester", queryString(sqlite, "SELECT userName FROM favorite WHERE bangumiId = 'b1'"))
            assertEquals("3", queryString(sqlite, "SELECT episodeNo FROM episode WHERE id = 'e1'"))
            assertEquals("/media/e1.mp4", queryString(sqlite, "SELECT url FROM videofile WHERE id = 'v1'"))
            assertEquals("12.5", queryString(sqlite, "SELECT lastWatchPosition FROM watchprogress WHERE rid = 'w1'"))
            assertEquals("1", queryString(sqlite, "SELECT COUNT(*) FROM OnAir WHERE bangumiId = 'b1'"))

            // 2. 新表可用: 表存在, 两条索引齐全
            assertEquals(
                "1",
                queryString(sqlite, "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'download_task'")
            )
            val indices = mutableSetOf<String>()
            sqlite.query("PRAGMA index_list('download_task')").use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    indices.add(cursor.getString(nameIndex))
                }
            }
            assertTrue(indices.contains("index_download_task_bangumiId"))
            assertTrue(indices.contains("index_download_task_status"))

            // 3. 迁移后的表能直接按实体读写
            val dao = database.downloadDao()
            val episodeId = UUID.randomUUID()
            dao.insertOrReplace(
                DownloadTaskEntity(
                    episodeId = episodeId,
                    bangumiId = UUID.randomUUID(),
                    episodeNo = 3,
                    status = DownloadStatus.PENDING.code,
                    createdAt = 1L,
                    updatedAt = 1L,
                    totalBytes = 100L
                )
            )
            assertEquals(DownloadStatus.PENDING.code, dao.queryByEpisodeId(episodeId)?.status)
            dao.deleteByEpisodeId(episodeId)
            assertNull(dao.queryByEpisodeId(episodeId))
        } finally {
            database.close()
        }
    }

    /** 用真实 v7 建表 SQL 落一个 v7 数据库, 然后立刻关闭, 交给 Room 打开迁移. */
    private fun createV7Database() {
        context.deleteDatabase(DB_NAME)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(DB_NAME)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        V7_SCHEMA.forEach { db.execSQL(it) }
                        V7_SEED.forEach { db.execSQL(it) }
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()
    }

    private fun queryString(db: SupportSQLiteDatabase, sql: String): String? =
        db.query(sql).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
}
