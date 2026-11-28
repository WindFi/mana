package me.sunzheng.mana

import android.content.Context
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.sunzheng.mana.core.net.v2.database.*
import me.sunzheng.mana.download.db.DownloadTaskEntity
import me.sunzheng.mana.download.model.DownloadStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.*


@RunWith(AndroidJUnit4::class)
class DataBaseTest {
    @get:Rule
    var instantTaskExecutorRule = InstantTaskExecutorRule()
    private var userName: String = "test"
    private lateinit var favriouteDao: FavirouteDao
    private lateinit var bangumiDao: BangumiDao

    private lateinit var db: AppDatabase

    @Before
    fun createDb() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        favriouteDao = db.favriouteDao()
        bangumiDao = db.bangumiDao()
    }

    @After
    fun close() {
        db.close()
    }

    var bangumiList = (1 until 20).map {
        BangumiEntity(
            id = UUID.randomUUID(),
            name = "${it}",
            type = 2,
            status = 1
        )
    }

    @Test
    fun insertBangumi() {
        bangumiList.forEach {
            bangumiDao.insert(it)
        }
        var result = bangumiDao.queryList(type = 2)
        assert(result.size == bangumiList.size)

        bangumiList.map { FavriouteEntity(bangumiId = it.id, status = 3, userName = userName) }
            .forEach {
                favriouteDao.insert(it)
            }
        FavriouteEntity(bangumiList[0].id, status = 3, userName = "null").run {
            favriouteDao.insert(this)
        }
        FavriouteEntity(bangumiList[0].id, status = 4, userName = userName).run {
            favriouteDao.insert(this)
        }
        var mResult = favriouteDao.queryBangumiList(3, userName)
            .sortedBy { it.entity.name?.toInt() }
        assert(mResult.size == bangumiList.size)
    }

    @Test
    fun updateFavrioute() {

    }

    @Test
    fun downloadDaoCrudAndColdStartReset() {
        val dao = db.downloadDao()
        val episodeId = UUID.randomUUID()
        val bangumiId = UUID.randomUUID()
        val videoFileId = UUID.randomUUID()

        dao.insertOrReplace(
            DownloadTaskEntity(
                episodeId = episodeId,
                bangumiId = bangumiId,
                episodeNo = 1,
                status = DownloadStatus.PENDING.code,
                createdAt = 1L,
                updatedAt = 1L,
                totalBytes = 100L
            )
        )
        assertEquals(DownloadStatus.PENDING.code, dao.queryByEpisodeId(episodeId)?.status)

        dao.updateProgress(episodeId, 40L, 100L, DownloadStatus.DOWNLOADING.code, 2L)
        dao.updateMetadata(episodeId, 100L, "etag", "last-modified", 3L)
        dao.updateSource(episodeId, videoFileId, "/media/ep1.mp4", "/tmp/ep1.part", 4L)
        dao.queryByEpisodeId(episodeId)!!.run {
            assertEquals(40L, downloadedBytes)
            assertEquals(videoFileId, this.videoFileId)
            assertEquals("/tmp/ep1.part", tempFilePath)
        }
        assertEquals(1, dao.queryByStatusOrderByCreatedAsc(DownloadStatus.DOWNLOADING.code).size)

        // 冷启动归位
        dao.resetActiveTasksOnColdStart(
            DownloadStatus.DOWNLOADING.code,
            DownloadStatus.PENDING.code,
            DownloadStatus.PAUSED.code,
            5L
        )
        assertEquals(DownloadStatus.PAUSED.code, dao.queryByEpisodeId(episodeId)?.status)

        // 断点恢复 -> 完成
        dao.updateProgress(episodeId, 100L, 100L, DownloadStatus.DOWNLOADING.code, 6L)
        dao.markCompleted(episodeId, DownloadStatus.COMPLETED.code, "/tmp/ep1.mp4", 100L, 7L)
        dao.queryByEpisodeId(episodeId)!!.run {
            assertEquals(DownloadStatus.COMPLETED.code, status)
            assertEquals("/tmp/ep1.mp4", localFilePath)
            assertNull(tempFilePath)
        }

        dao.deleteByEpisodeId(episodeId)
        assertNull(dao.queryByEpisodeId(episodeId))
    }

    /**
     * CRer 阻塞项 1-3 的数据层契约: 高频进度回写与失败回写都必须带状态断言,
     * 否则取消 / 暂停后迟到的回调会把状态又写回 `DOWNLOADING` 或误标 `FAILED`.
     */
    @Test
    fun downloadDaoConditionalUpdatesRespectStatus() {
        val dao = db.downloadDao()
        val episodeId = UUID.randomUUID()
        val bangumiId = UUID.randomUUID()
        dao.insertOrReplace(
            DownloadTaskEntity(
                episodeId = episodeId,
                bangumiId = bangumiId,
                episodeNo = 1,
                status = DownloadStatus.DOWNLOADING.code,
                createdAt = 1L,
                updatedAt = 1L,
                totalBytes = 100L
            )
        )

        // 仍在下载中: 条件更新生效
        assertEquals(
            1,
            dao.updateProgressIfStatus(
                episodeId, 30L, 100L, DownloadStatus.DOWNLOADING.code, 2L
            )
        )

        // 暂停后: 迟到的进展回调与取消引发的 IO 异常都不得改写状态
        dao.updateProgress(episodeId, 30L, 100L, DownloadStatus.PAUSED.code, 3L)
        assertEquals(
            0,
            dao.updateProgressIfStatus(
                episodeId, 60L, 100L, DownloadStatus.DOWNLOADING.code, 4L
            )
        )
        assertEquals(
            0,
            dao.updateStatusIfStatus(
                episodeId,
                DownloadStatus.DOWNLOADING.code,
                DownloadStatus.FAILED.code,
                "late failure",
                5L
            )
        )
        dao.queryByEpisodeId(episodeId)!!.run {
            assertEquals(DownloadStatus.PAUSED.code, status)
            assertEquals(30L, downloadedBytes)
            assertNull(errorMessage)
        }

        dao.deleteByEpisodeId(episodeId)
    }
}
