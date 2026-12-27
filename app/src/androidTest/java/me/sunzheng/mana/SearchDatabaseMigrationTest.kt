package me.sunzheng.mana

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.core.net.v2.database.BangumiEntity
import me.sunzheng.mana.core.net.v2.database.BangumiFtsEntity
import me.sunzheng.mana.core.net.v2.database.BangumiSearchMetaEntity
import me.sunzheng.mana.core.net.v2.di.MIGRATION_10_11
import me.sunzheng.mana.core.net.v2.di.MIGRATION_9_10
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.home.search.domain.SearchTokenizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * MANA-25 / T2: Room v9 -> v10(`MIGRATION_9_10`, MANA-90) -> v11(`MIGRATION_10_11`, MANA-25) 迁移,
 * 既有 7 表零丢失, 外键子行安全 Upsert 与 FTS4 原子更新无重复行仪器测试.
 */
@RunWith(AndroidJUnit4::class)
class SearchDatabaseMigrationTest {

    private companion object {
        const val DB_NAME_V9 = "mana-search-migration-9-11-test.db"
        const val DB_NAME_BRANCH_V10 = "mana-search-migration-branch-10-11-test.db"

        val BRANCH_V10_FTS_SCHEMA = listOf(
            """CREATE VIRTUAL TABLE IF NOT EXISTS `bangumi_fts` USING FTS4(
                `bangumiId` TEXT NOT NULL,
                `nameTokens` TEXT NOT NULL,
                `nameCnTokens` TEXT NOT NULL,
                `summaryTokens` TEXT NOT NULL
            )""",
            """CREATE TABLE IF NOT EXISTS `bangumi_search_meta` (
                `bangumiId` TEXT NOT NULL,
                `contentHash` INTEGER NOT NULL,
                `indexedAt` INTEGER NOT NULL,
                `indexVersion` INTEGER NOT NULL DEFAULT 1,
                PRIMARY KEY(`bangumiId`)
            )""",
            "CREATE INDEX IF NOT EXISTS `index_bangumi_search_meta_indexVersion` ON `bangumi_search_meta` (`indexVersion`)",
        )

        val V9_SCHEMA = listOf(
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
            """CREATE TABLE IF NOT EXISTS `download_task` (
                `episodeId` TEXT NOT NULL,
                `bangumiId` TEXT NOT NULL,
                `videoFileId` TEXT,
                `bangumiName` TEXT,
                `bangumiNameCn` TEXT,
                `episodeNo` INTEGER NOT NULL DEFAULT 0,
                `episodeName` TEXT,
                `episodeNameCn` TEXT,
                `coverUrl` TEXT,
                `sourceUrl` TEXT,
                `localFilePath` TEXT,
                `tempFilePath` TEXT,
                `downloadedBytes` INTEGER NOT NULL DEFAULT 0,
                `totalBytes` INTEGER NOT NULL DEFAULT 0,
                `etag` TEXT,
                `lastModified` TEXT,
                `status` INTEGER NOT NULL DEFAULT 1,
                `errorMessage` TEXT,
                `createdAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                `storageRootUri` TEXT,
                `fileLastModified` INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(`episodeId`)
            )""",
            "CREATE INDEX IF NOT EXISTS `index_download_task_bangumiId` ON `download_task` (`bangumiId`)",
            "CREATE INDEX IF NOT EXISTS `index_download_task_status` ON `download_task` (`status`)",
        )
    }

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(DB_NAME_V9)
        context.deleteDatabase(DB_NAME_BRANCH_V10)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(DB_NAME_V9)
        context.deleteDatabase(DB_NAME_BRANCH_V10)
    }

    @Test
    fun migration9To11PreservesAllSevenTablesAndSupportsSafeUpsertAndDeduplicatedFts() {
        val bangumiId = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val episodeId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val videoFileId = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val watchProgressId = UUID.fromString("44444444-4444-4444-4444-444444444444")

        createV9Database(
            dbName = DB_NAME_V9,
            bangumiId = bangumiId,
            episodeId = episodeId,
            videoFileId = videoFileId,
            watchProgressId = watchProgressId,
        )

        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME_V9)
            .addMigrations(MIGRATION_9_10, MIGRATION_10_11)
            .allowMainThreadQueries()
            .build()

        try {
            val sqlite = database.openHelper.writableDatabase
            assertEquals(11, sqlite.version)

            // 1. 既有 7 张表零丢失
            assertEquals(
                "葬送のフリーレン",
                queryString(sqlite, "SELECT name FROM bangumi WHERE id = '$bangumiId'")
            )
            assertEquals(
                "3",
                queryString(sqlite, "SELECT status FROM favorite WHERE bangumiId = '$bangumiId'")
            )
            assertEquals(
                "5",
                queryString(sqlite, "SELECT episodeNo FROM episode WHERE id = '$episodeId'")
            )
            assertEquals(
                "/media/e5.mp4",
                queryString(sqlite, "SELECT url FROM videofile WHERE id = '$videoFileId'")
            )
            assertEquals(
                "42.5",
                queryString(sqlite, "SELECT lastWatchPosition FROM watchprogress WHERE rid = '$watchProgressId'")
            )
            assertEquals(
                "1",
                queryString(sqlite, "SELECT COUNT(*) FROM OnAir WHERE bangumiId = '$bangumiId'")
            )
            assertEquals(
                "/storage/emulated/0/e5.mp4",
                queryString(sqlite, "SELECT localFilePath FROM download_task WHERE episodeId = '$episodeId'")
            )

            // 2. 新建派生表与索引就绪(含 MANA-90 v10 表与 MANA-25 v11 表)
            assertEquals(
                "1",
                queryString(sqlite, "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'pending_watch_progress'")
            )
            assertEquals(
                "1",
                queryString(sqlite, "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'bangumi_fts'")
            )
            assertEquals(
                "1",
                queryString(sqlite, "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'bangumi_search_meta'")
            )
            val metaIndices = mutableSetOf<String>()
            sqlite.query("PRAGMA index_list('bangumi_search_meta')").use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    metaIndices.add(cursor.getString(nameIndex))
                }
            }
            assertTrue(metaIndices.contains("index_bangumi_search_meta_indexVersion"))

            // 3. 外键子行存在时 upsertSummaryFields 安全更新且不擦除 eps/status/createTime 与 favorite
            database.bangumiDao().upsertSummaryFields(
                listOf(
                    BangumiEntity(
                        id = bangumiId,
                        bgmId = 101,
                        name = "葬送のフリーレン",
                        nameCn = "葬送的芙莉莲",
                        summary = "更新后的简介内容",
                        type = 2,
                        eps = 0,
                        status = 0,
                        createTime = 0L,
                    )
                )
            )
            val updatedRow = database.bangumiDao().queryById(bangumiId)
            assertEquals("更新后的简介内容", updatedRow.summary)
            assertEquals(28, updatedRow.eps)
            assertEquals(2, updatedRow.status)
            assertEquals(1700000000L, updatedRow.createTime)
            assertEquals(
                "3",
                queryString(sqlite, "SELECT status FROM favorite WHERE bangumiId = '$bangumiId'")
            )

            // 4. FTS4 同 bangumiId 连续两次更新绝不产生重复 rowid
            val ftsDao = database.bangumiFtsDao()
            val idStr = bangumiId.toString()
            ftsDao.replaceDocument(
                fts = BangumiFtsEntity(
                    bangumiId = idStr,
                    nameTokens = SearchTokenizer.indexText("葬送のフリーレン"),
                    nameCnTokens = SearchTokenizer.indexText("葬送的芙莉莲"),
                    summaryTokens = SearchTokenizer.indexText("旧版本简介关键词"),
                ),
                meta = BangumiSearchMetaEntity(
                    bangumiId = idStr,
                    contentHash = 100L,
                    indexedAt = 1000L,
                    indexVersion = 1,
                ),
            )
            ftsDao.replaceDocument(
                fts = BangumiFtsEntity(
                    bangumiId = idStr,
                    nameTokens = SearchTokenizer.indexText("葬送のフリーレン"),
                    nameCnTokens = SearchTokenizer.indexText("葬送的芙莉莲"),
                    summaryTokens = SearchTokenizer.indexText("星辰旅途新简介"),
                ),
                meta = BangumiSearchMetaEntity(
                    bangumiId = idStr,
                    contentHash = 200L,
                    indexedAt = 2000L,
                    indexVersion = 1,
                ),
            )
            assertEquals(1, ftsDao.countFtsRowsForBangumi(idStr))
            assertEquals(
                "1",
                queryString(sqlite, "SELECT COUNT(*) FROM bangumi_fts WHERE bangumiId = '$idStr'")
            )

            val oldPlan = SearchTokenizer.buildQueryPlan("旧版本") as SearchTokenizer.FtsQueryPlan.Match
            val newPlan = SearchTokenizer.buildQueryPlan("星辰") as SearchTokenizer.FtsQueryPlan.Match
            assertTrue(ftsDao.searchMatchingBangumiIds(oldPlan.matchExpression, 10).isEmpty())
            assertEquals(listOf(idStr), ftsDao.searchMatchingBangumiIds(newPlan.matchExpression, 10))
        } finally {
            database.close()
        }
    }

    @Test
    fun migrationBranchV10To11AddsPendingWatchProgressAndPreservesFtsAndBusinessData() {
        val bangumiId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val episodeId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        val videoFileId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")
        val watchProgressId = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd")

        createBranchV10FtsOnlyDatabase(
            dbName = DB_NAME_BRANCH_V10,
            bangumiId = bangumiId,
            episodeId = episodeId,
            videoFileId = videoFileId,
            watchProgressId = watchProgressId,
        )

        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME_BRANCH_V10)
            .addMigrations(MIGRATION_10_11)
            .allowMainThreadQueries()
            .build()

        try {
            val sqlite = database.openHelper.writableDatabase
            assertEquals(11, sqlite.version)

            // 1. MANA-90 pending_watch_progress table & both indices are idempotently created
            assertEquals(
                "1",
                queryString(
                    sqlite,
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'pending_watch_progress'"
                )
            )
            val pendingIndices = queryIndices(sqlite, "pending_watch_progress")
            assertTrue(pendingIndices.contains("index_pending_watch_progress_user_origin_status"))
            assertTrue(pendingIndices.contains("index_pending_watch_progress_bangumiId"))

            // 2. Existing 7 business tables are preserved without data loss
            assertEquals(
                "葬送のフリーレン",
                queryString(sqlite, "SELECT name FROM bangumi WHERE id = '$bangumiId'")
            )
            assertEquals(
                "3",
                queryString(sqlite, "SELECT status FROM favorite WHERE bangumiId = '$bangumiId'")
            )
            assertEquals(
                "5",
                queryString(sqlite, "SELECT episodeNo FROM episode WHERE id = '$episodeId'")
            )
            assertEquals(
                "/media/e5.mp4",
                queryString(sqlite, "SELECT url FROM videofile WHERE id = '$videoFileId'")
            )
            assertEquals(
                "42.5",
                queryString(sqlite, "SELECT lastWatchPosition FROM watchprogress WHERE rid = '$watchProgressId'")
            )
            assertEquals(
                "1",
                queryString(sqlite, "SELECT COUNT(*) FROM OnAir WHERE bangumiId = '$bangumiId'")
            )
            assertEquals(
                "/storage/emulated/0/e5.mp4",
                queryString(sqlite, "SELECT localFilePath FROM download_task WHERE episodeId = '$episodeId'")
            )

            // 3. Existing FTS4 & meta rows remain intact and searchable
            val ftsDao = database.bangumiFtsDao()
            val idStr = bangumiId.toString()
            assertEquals(1, ftsDao.countFtsRowsForBangumi(idStr))
            assertEquals(
                "1",
                queryString(sqlite, "SELECT COUNT(*) FROM bangumi_search_meta WHERE bangumiId = '$idStr'")
            )
            val plan = SearchTokenizer.buildQueryPlan("既有索引") as SearchTokenizer.FtsQueryPlan.Match
            assertEquals(listOf(idStr), ftsDao.searchMatchingBangumiIds(plan.matchExpression, 10))
        } finally {
            database.close()
        }
    }

    private fun createBranchV10FtsOnlyDatabase(
        dbName: String,
        bangumiId: UUID,
        episodeId: UUID,
        videoFileId: UUID,
        watchProgressId: UUID,
    ) {
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(10) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        V9_SCHEMA.forEach { db.execSQL(it) }
                        BRANCH_V10_FTS_SCHEMA.forEach { db.execSQL(it) }
                        seedBusinessTables(db, bangumiId, episodeId, videoFileId, watchProgressId)
                        val idStr = bangumiId.toString()
                        db.execSQL(
                            "INSERT INTO bangumi_fts (bangumiId, nameTokens, nameCnTokens, summaryTokens) VALUES (?, ?, ?, ?)",
                            arrayOf<Any>(
                                idStr,
                                SearchTokenizer.indexText("葬送のフリーレン"),
                                SearchTokenizer.indexText("葬送的芙莉莲"),
                                SearchTokenizer.indexText("既有索引简介内容"),
                            )
                        )
                        db.execSQL(
                            "INSERT INTO bangumi_search_meta (bangumiId, contentHash, indexedAt, indexVersion) VALUES (?, ?, ?, ?)",
                            arrayOf<Any>(idStr, 999L, 123456L, 1)
                        )
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()
    }

    private fun seedBusinessTables(
        db: SupportSQLiteDatabase,
        bangumiId: UUID,
        episodeId: UUID,
        videoFileId: UUID,
        watchProgressId: UUID,
    ) {
        db.execSQL(
            "INSERT INTO bangumi (id, bgmId, name, nameCn, summary, createTime, updateTime, epsNoOffset, type, airWeekday, deleteMark, eps, status) " +
                "VALUES (?, 101, '葬送のフリーレン', '葬送的芙莉莲', '初始简介', 1700000000, 1700000100, 0, 2, 5, 0, 28, 2)",
            arrayOf<Any>(bangumiId.toString())
        )
        db.execSQL(
            "INSERT INTO episode (id, status, episodeNo, updateTime, bgmEpsId, bangumiId, createTime) " +
                "VALUES (?, 2, 5, 1, 15, ?, 1)",
            arrayOf<Any>(episodeId.toString(), bangumiId.toString())
        )
        db.execSQL(
            "INSERT INTO favorite (bangumiId, status, userName, unwatched_count, favorite_update_time) " +
                "VALUES (?, 3, 'tester', 2, 777)",
            arrayOf<Any>(bangumiId.toString())
        )
        db.execSQL(
            "INSERT INTO videofile (id, status, resolutionW, resolutionH, duration, episodeId, bangumiId, url, downloadUrl) " +
                "VALUES (?, 2, 1920, 1080, 0, ?, ?, '/media/e5.mp4', '/media/e5-download.mp4')",
            arrayOf<Any>(videoFileId.toString(), episodeId.toString(), bangumiId.toString())
        )
        db.execSQL(
            "INSERT INTO watchprogress (rid, userName, lastWatchPosition, bangumiId, watchStatus, episodeId, percentage, lastWatchTime, isFinised) " +
                "VALUES (?, 'tester', 42.5, ?, 0, ?, 0.5, 1.5, 0)",
            arrayOf<Any>(watchProgressId.toString(), bangumiId.toString(), episodeId.toString())
        )
        db.execSQL(
            "INSERT INTO OnAir (bangumiId) VALUES (?)",
            arrayOf<Any>(bangumiId.toString())
        )
        db.execSQL(
            "INSERT INTO download_task (episodeId, bangumiId, videoFileId, bangumiName, episodeNo, localFilePath, downloadedBytes, totalBytes, status, createdAt, updatedAt, storageRootUri, fileLastModified) " +
                "VALUES (?, ?, ?, '葬送のフリーレン', 5, '/storage/emulated/0/e5.mp4', 2048, 2048, ?, 10, 100, NULL, 0)",
            arrayOf<Any>(
                episodeId.toString(),
                bangumiId.toString(),
                videoFileId.toString(),
                DownloadStatus.COMPLETED.code,
            )
        )
    }

    private fun createV9Database(
        dbName: String,
        bangumiId: UUID,
        episodeId: UUID,
        videoFileId: UUID,
        watchProgressId: UUID,
    ) {
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        V9_SCHEMA.forEach { db.execSQL(it) }
                        seedBusinessTables(db, bangumiId, episodeId, videoFileId, watchProgressId)
                    }

                    override fun onUpgrade(
                        db: SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int,
                    ) = Unit
                })
                .build()
        )
        helper.writableDatabase.close()
    }

    private fun queryIndices(db: SupportSQLiteDatabase, tableName: String): Set<String> {
        val indices = mutableSetOf<String>()
        db.query("PRAGMA index_list('$tableName')").use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                indices.add(cursor.getString(nameIndex))
            }
        }
        return indices
    }

    private fun queryString(db: SupportSQLiteDatabase, sql: String): String? =
        db.query(sql).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
}
