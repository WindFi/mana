package me.sunzheng.mana

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.core.net.v2.database.AppDatabase
import me.sunzheng.mana.core.net.v2.di.MIGRATION_10_11
import me.sunzheng.mana.core.net.v2.di.MIGRATION_7_8
import me.sunzheng.mana.core.net.v2.di.MIGRATION_8_9
import me.sunzheng.mana.core.net.v2.di.MIGRATION_9_10
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import me.sunzheng.mana.watchprogress.db.PendingWatchProgressEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * MANA-12 / T1: `MIGRATION_7_8` 与 `MIGRATION_8_9` 的 SQL 契约, 无损性与 Room schema 一致性.
 *
 * 工程未导出 Room schema(`exportSchema = false`), 因此这里:
 * 1. 用真实 v7 / v8 建表 SQL 构造旧版本数据库并写入种子数据;
 * 2. 用真实 [AppDatabase](v9, 不加 `fallbackToDestructiveMigration`)打开它, 触发
 *    `MIGRATION_7_8` / `MIGRATION_8_9` 以及 Room 的全量 schema 校验(7 张表逐列比对,
 *    任何偏差都会直接抛 "Migration didn't properly handle ...");
 * 3. 断言既有 6 张表及 v8 存量下载任务数据零丢失, 新增列默认值(`storageRootUri == null`,
 *    `fileLastModified == 0L`)准确, 新增 DAO 原子方法读写正常.
 */
@RunWith(AndroidJUnit4::class)
class DownloadDatabaseMigrationTest {

    private companion object {
        const val DB_NAME_V7 = "mana-migration-7-11-test.db"
        const val DB_NAME_V8 = "mana-migration-8-11-test.db"
        const val DB_NAME_V9 = "mana-migration-9-11-test.db"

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

        /** 真实 v8 `download_task` 建表 SQL(不含 v9 的 `storageRootUri` / `fileLastModified`). */
        val V8_DOWNLOAD_SCHEMA = listOf(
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
                PRIMARY KEY(`episodeId`)
            )""",
            "CREATE INDEX IF NOT EXISTS `index_download_task_bangumiId` ON `download_task` (`bangumiId`)",
            "CREATE INDEX IF NOT EXISTS `index_download_task_status` ON `download_task` (`status`)",
        )
        /** Real v9 `download_task` schema (includes `storageRootUri` / `fileLastModified`). */
        val V9_DOWNLOAD_SCHEMA = listOf(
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
        context.deleteDatabase(DB_NAME_V7)
        context.deleteDatabase(DB_NAME_V8)
        context.deleteDatabase(DB_NAME_V9)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(DB_NAME_V7)
        context.deleteDatabase(DB_NAME_V8)
        context.deleteDatabase(DB_NAME_V9)
    }

    @Test
    fun migration7To8To9To10To11KeepsExistingDataAndMatchesRoomSchema() {
        createV7Database(DB_NAME_V7)
        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME_V7)
            .addMigrations(MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
            .allowMainThreadQueries()
            .build()
        try {
            // 打开即执行 v7 -> v8 -> v9 -> v10 -> v11 迁移 + Room 全量 schema 校验.
            val sqlite = database.openHelper.writableDatabase
            assertEquals(11, sqlite.version)

            // 1. 既有 6 张表数据零丢失
            assertEquals("existing-bangumi", queryString(sqlite, "SELECT name FROM bangumi WHERE id = 'b1'"))
            assertEquals("777", queryString(sqlite, "SELECT favorite_update_time FROM favorite WHERE bangumiId = 'b1'"))
            assertEquals("tester", queryString(sqlite, "SELECT userName FROM favorite WHERE bangumiId = 'b1'"))
            assertEquals("3", queryString(sqlite, "SELECT episodeNo FROM episode WHERE id = 'e1'"))
            assertEquals("/media/e1.mp4", queryString(sqlite, "SELECT url FROM videofile WHERE id = 'v1'"))
            assertEquals("12.5", queryString(sqlite, "SELECT lastWatchPosition FROM watchprogress WHERE rid = 'w1'"))
            assertEquals("1", queryString(sqlite, "SELECT COUNT(*) FROM OnAir WHERE bangumiId = 'b1'"))

            // 2. 新表与索引齐全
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

            // 3. 迁移后的表可直接按 v9 实体读写(含 storageRootUri 与 fileLastModified)
            val dao = database.downloadDao()
            val episodeId = UUID.randomUUID()
            val bangumiId = UUID.randomUUID()
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AMana"
            dao.insertOrReplace(
                DownloadTaskEntity(
                    episodeId = episodeId,
                    bangumiId = bangumiId,
                    episodeNo = 3,
                    status = DownloadStatus.PENDING.code,
                    createdAt = 1L,
                    updatedAt = 1L,
                    totalBytes = 100L,
                    storageRootUri = treeUri,
                    fileLastModified = 123456789L
                )
            )
            val loaded = dao.queryByEpisodeId(episodeId)
            assertEquals(DownloadStatus.PENDING.code, loaded?.status)
            assertEquals(treeUri, loaded?.storageRootUri)
            assertEquals(123456789L, loaded?.fileLastModified)
            assertEquals(listOf(treeUri), dao.queryDistinctCustomStorageUris())
            assertEquals(1, dao.queryByBangumiId(bangumiId).size)
            dao.deleteByEpisodeId(episodeId)
            assertNull(dao.queryByEpisodeId(episodeId))

            // 4. Verify pending_watch_progress table and indices exist after full chain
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
        } finally {
            database.close()
        }
    }

    @Test
    fun migration8To9To10To11PreservesLegacyDownloadTasksWithDefaults() {
        val existingEpisodeId = UUID.randomUUID()
        val existingBangumiId = UUID.randomUUID()
        val existingVideoFileId = UUID.randomUUID()
        createV8Database(
            dbName = DB_NAME_V8,
            episodeId = existingEpisodeId,
            bangumiId = existingBangumiId,
            videoFileId = existingVideoFileId
        )

        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME_V8)
            .addMigrations(MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
            .allowMainThreadQueries()
            .build()
        try {
            val sqlite = database.openHelper.writableDatabase
            assertEquals(11, sqlite.version)

            val dao = database.downloadDao()
            val migrated = dao.queryByEpisodeId(existingEpisodeId)
            assertEquals(existingEpisodeId, migrated?.episodeId)
            assertEquals(existingBangumiId, migrated?.bangumiId)
            assertEquals(existingVideoFileId, migrated?.videoFileId)
            assertEquals("/storage/emulated/0/e1.mp4", migrated?.localFilePath)
            assertEquals(2048L, migrated?.downloadedBytes)
            assertEquals(2048L, migrated?.totalBytes)
            assertEquals(DownloadStatus.COMPLETED.code, migrated?.status)
            assertNull(migrated?.storageRootUri)
            assertEquals(0L, migrated?.fileLastModified)
            assertTrue(dao.queryDistinctCustomStorageUris().isEmpty())

            // 验证新增原子 SQL 在迁移后的库上均可正常执行
            val invalidated = dao.invalidateCompletedToFailed(
                episodeId = existingEpisodeId,
                expectedCompletedStatus = DownloadStatus.COMPLETED.code,
                failedStatus = DownloadStatus.FAILED.code,
                errorMessage = "deleted externally",
                updatedAt = 200L
            )
            assertEquals(1, invalidated)
            val afterInvalidate = dao.queryByEpisodeId(existingEpisodeId)
            assertEquals(DownloadStatus.FAILED.code, afterInvalidate?.status)
            assertNull(afterInvalidate?.localFilePath)
            assertEquals(0L, afterInvalidate?.downloadedBytes)
            assertEquals(0L, afterInvalidate?.fileLastModified)

            val customTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMana"
            dao.updateSourceAndStorage(
                episodeId = existingEpisodeId,
                videoFileId = existingVideoFileId,
                sourceUrl = "https://example.com/media/e1.mp4",
                tempFilePath = "content://doc/part1",
                storageRootUri = customTreeUri,
                downloadedBytes = 512L,
                fileLastModified = 5555L,
                updatedAt = 300L
            )
            assertEquals(listOf(customTreeUri), dao.queryDistinctCustomStorageUris())

            val resetCount = dao.resetCorruptedPartIfIdle(
                episodeId = existingEpisodeId,
                pausedStatus = DownloadStatus.PAUSED.code,
                failedStatus = DownloadStatus.FAILED.code,
                updatedAt = 400L
            )
            assertEquals(1, resetCount)
            val afterReset = dao.queryByEpisodeId(existingEpisodeId)
            assertNull(afterReset?.tempFilePath)
            assertEquals(0L, afterReset?.downloadedBytes)
            assertEquals(0L, afterReset?.fileLastModified)

            dao.updateSnapshotAndStatus(
                episodeId = existingEpisodeId,
                downloadedBytes = 1024L,
                totalBytes = 2048L,
                fileLastModified = 6666L,
                status = DownloadStatus.DOWNLOADING.code,
                errorMessage = null,
                updatedAt = 500L
            )
            val failedCount = dao.failWithSnapshotIfStatus(
                episodeId = existingEpisodeId,
                expectedStatus = DownloadStatus.DOWNLOADING.code,
                failedStatus = DownloadStatus.FAILED.code,
                downloadedBytes = 1024L,
                fileLastModified = 6666L,
                errorMessage = "insufficient space",
                updatedAt = 600L
            )
            assertEquals(1, failedCount)

            dao.markCompletedWithStorage(
                episodeId = existingEpisodeId,
                status = DownloadStatus.COMPLETED.code,
                localFilePath = "content://doc/final1",
                storageRootUri = customTreeUri,
                size = 2048L,
                fileLastModified = 7777L,
                updatedAt = 700L
            )
            val completed = dao.queryByEpisodeId(existingEpisodeId)
            assertEquals(DownloadStatus.COMPLETED.code, completed?.status)
            assertEquals("content://doc/final1", completed?.localFilePath)
            assertEquals(customTreeUri, completed?.storageRootUri)
            assertEquals(7777L, completed?.fileLastModified)
        } finally {
            database.close()
        }
    }

    @Test
    fun migration9To10To11AddsPendingWatchProgressTableLosslessly() {
        val existingEpisodeId = UUID.randomUUID()
        val existingBangumiId = UUID.randomUUID()
        val existingVideoFileId = UUID.randomUUID()
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AMana"
        createV9Database(
            dbName = DB_NAME_V9,
            episodeId = existingEpisodeId,
            bangumiId = existingBangumiId,
            videoFileId = existingVideoFileId,
            storageRootUri = treeUri
        )

        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME_V9)
            .addMigrations(MIGRATION_9_10, MIGRATION_10_11)
            .allowMainThreadQueries()
            .build()
        try {
            val sqlite = database.openHelper.writableDatabase
            assertEquals(11, sqlite.version)

            // Existing v9 tables remain intact.
            assertEquals("existing-bangumi", queryString(sqlite, "SELECT name FROM bangumi WHERE id = 'b1'"))
            val legacyTask = database.downloadDao().queryByEpisodeId(existingEpisodeId)
            assertEquals(treeUri, legacyTask?.storageRootUri)
            assertEquals(999L, legacyTask?.fileLastModified)

            // New indices exist.
            val indices = queryIndices(sqlite, "pending_watch_progress")
            assertTrue(indices.contains("index_pending_watch_progress_user_origin_status"))
            assertTrue(indices.contains("index_pending_watch_progress_bangumiId"))

            // Foreign-key-free pending_watch_progress read/write and CAS SQL contract.
            val pendingDao = database.pendingWatchProgressDao()
            val orphanEpisodeId = UUID.randomUUID()
            val orphanBangumiId = UUID.randomUUID()
            val origin = "http://mana.example.test"
            pendingDao.upsert(
                PendingWatchProgressEntity(
                    userName = "tester",
                    episodeId = orphanEpisodeId,
                    bangumiId = orphanBangumiId,
                    hostOrigin = origin,
                    lastWatchPosition = 123.5f,
                    percentage = 0.5f,
                    isFinished = false,
                    lastWatchTimeMs = 1_798_000_000_123L,
                    updatedAtMs = 100L
                )
            )
            assertEquals(1, pendingDao.countPending("tester", origin))
            assertEquals(1, pendingDao.queryDuePending("tester", origin, nowMs = 100L, limit = 20).size)

            // Stale snapshot CAS delete must keep newer row.
            assertEquals(0, pendingDao.deleteIfNotUpdatedAfter("tester", orphanEpisodeId, snapshotUpdatedAtMs = 99L))
            assertNotNull(pendingDao.queryByKey("tester", orphanEpisodeId))

            // Retryable failure and backoff reset work.
            assertEquals(
                1,
                pendingDao.recordRetryableFailure(
                    userName = "tester",
                    episodeId = orphanEpisodeId,
                    snapshotUpdatedAtMs = 100L,
                    retryCount = 1,
                    nextRetryAtMs = 30_100L,
                    lastError = "timeout"
                )
            )
            assertTrue(pendingDao.queryDuePending("tester", origin, nowMs = 100L, limit = 20).isEmpty())
            assertEquals(1, pendingDao.resetRetryBackoff("tester", origin))
            assertEquals(1, pendingDao.queryDuePending("tester", origin, nowMs = 100L, limit = 20).size)

            // Matching snapshot CAS delete removes row.
            assertEquals(1, pendingDao.deleteIfNotUpdatedAfter("tester", orphanEpisodeId, snapshotUpdatedAtMs = 100L))
            assertNull(pendingDao.queryByKey("tester", orphanEpisodeId))
        } finally {
            database.close()
        }
    }

    /** 用真实 v7 建表 SQL 落一个 v7 数据库, 然后立刻关闭, 交给 Room 打开迁移. */
    private fun createV7Database(dbName: String) {
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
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

    /** 用真实 v8 建表 SQL 落一个含存量下载任务的 v8 数据库, 交给 Room 执行 `MIGRATION_8_9`. */
    private fun createV8Database(
        dbName: String,
        episodeId: UUID,
        bangumiId: UUID,
        videoFileId: UUID
    ) {
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(8) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        V7_SCHEMA.forEach { db.execSQL(it) }
                        V7_SEED.forEach { db.execSQL(it) }
                        V8_DOWNLOAD_SCHEMA.forEach { db.execSQL(it) }
                        db.execSQL(
                            "INSERT INTO download_task " +
                                "(episodeId, bangumiId, videoFileId, bangumiName, episodeNo, " +
                                "localFilePath, downloadedBytes, totalBytes, status, createdAt, updatedAt) " +
                                "VALUES (?, ?, ?, 'legacy-bangumi', 1, '/storage/emulated/0/e1.mp4', 2048, 2048, ?, 10, 100)",
                            arrayOf<Any>(
                                episodeId.toString(),
                                bangumiId.toString(),
                                videoFileId.toString(),
                                DownloadStatus.COMPLETED.code
                            )
                        )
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

    private fun createV9Database(
        dbName: String,
        episodeId: UUID,
        bangumiId: UUID,
        videoFileId: UUID,
        storageRootUri: String
    ) {
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        V7_SCHEMA.forEach { db.execSQL(it) }
                        V7_SEED.forEach { db.execSQL(it) }
                        V9_DOWNLOAD_SCHEMA.forEach { db.execSQL(it) }
                        db.execSQL(
                            "INSERT INTO download_task " +
                                "(episodeId, bangumiId, videoFileId, bangumiName, episodeNo, " +
                                "localFilePath, downloadedBytes, totalBytes, status, createdAt, updatedAt, " +
                                "storageRootUri, fileLastModified) " +
                                "VALUES (?, ?, ?, 'v9-bangumi', 1, '/storage/emulated/0/e1.mp4', 2048, 2048, ?, 10, 100, ?, 999)",
                            arrayOf<Any>(
                                episodeId.toString(),
                                bangumiId.toString(),
                                videoFileId.toString(),
                                DownloadStatus.COMPLETED.code,
                                storageRootUri
                            )
                        )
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
