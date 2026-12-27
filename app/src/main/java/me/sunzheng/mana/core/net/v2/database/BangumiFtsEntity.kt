package me.sunzheng.mana.core.net.v2.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * 本地番剧全文索引 FTS4 虚拟表(架构设计 v2.1 §3.1.2).
 *
 * 独立于 `bangumi` 主表以存储 CJK Bi-gram 预分词文本; 严禁引入 `home.search` 依赖.
 */
@Fts4(tokenizer = FtsOptions.TOKENIZER_SIMPLE)
@Entity(tableName = "bangumi_fts")
data class BangumiFtsEntity(
    @ColumnInfo(name = "bangumiId")
    val bangumiId: String,
    @ColumnInfo(name = "nameTokens")
    val nameTokens: String,
    @ColumnInfo(name = "nameCnTokens")
    val nameCnTokens: String,
    @ColumnInfo(name = "summaryTokens")
    val summaryTokens: String,
)

/**
 * FTS4 增量指纹与分词版本元数据表(架构设计 v2.1 §3.1.2).
 */
@Entity(
    tableName = "bangumi_search_meta",
    indices = [
        Index(
            value = ["indexVersion"],
            name = "index_bangumi_search_meta_indexVersion",
        ),
    ],
)
data class BangumiSearchMetaEntity(
    @PrimaryKey
    @ColumnInfo(name = "bangumiId")
    val bangumiId: String,
    @ColumnInfo(name = "contentHash")
    val contentHash: Long,
    @ColumnInfo(name = "indexedAt")
    val indexedAt: Long,
    @ColumnInfo(name = "indexVersion", defaultValue = "1")
    val indexVersion: Int = 1,
)

/**
 * FTS4 倒排检索 / 增量原子去重替换 / 存量回填 DAO(架构设计 v2.1 §3.1.2 / §3.1.3 / §3.1.4).
 */
@Dao
interface BangumiFtsDao {

    @Query(
        "SELECT bangumiId FROM bangumi_fts " +
            "WHERE bangumi_fts MATCH :matchQuery " +
            "LIMIT :limit"
    )
    fun searchMatchingBangumiIds(matchQuery: String, limit: Int): List<String>

    @Query("SELECT * FROM bangumi_search_meta WHERE bangumiId IN (:bangumiIds)")
    fun getMetaByIds(bangumiIds: List<String>): List<BangumiSearchMetaEntity>

    @Query("SELECT COUNT(*) FROM bangumi_search_meta")
    fun countMeta(): Int

    @Query("SELECT COUNT(*) FROM bangumi_search_meta WHERE indexVersion = :indexVersion")
    fun countMetaForVersion(indexVersion: Int): Int

    @Query(
        "SELECT COUNT(*) FROM bangumi b " +
            "LEFT JOIN bangumi_search_meta m ON b.id = m.bangumiId " +
            "WHERE m.bangumiId IS NULL OR m.indexVersion < :currentVersion"
    )
    fun countUnindexed(currentVersion: Int): Int

    @Query(
        "SELECT b.* FROM bangumi b " +
            "LEFT JOIN bangumi_search_meta m ON b.id = m.bangumiId " +
            "WHERE m.bangumiId IS NULL OR m.indexVersion < :currentVersion " +
            "ORDER BY b.id ASC LIMIT :batchSize"
    )
    fun queryUnindexedBatch(currentVersion: Int, batchSize: Int): List<BangumiEntity>

    @Query("SELECT COUNT(*) FROM bangumi_fts WHERE bangumiId = :bangumiId")
    fun countFtsRowsForBangumi(bangumiId: String): Int

    @Query("DELETE FROM bangumi_fts WHERE bangumiId = :bangumiId")
    fun deleteFtsByBangumiId(bangumiId: String)

    @Insert
    fun insertFts(entity: BangumiFtsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertMeta(meta: BangumiSearchMetaEntity)

    @Transaction
    fun replaceDocument(fts: BangumiFtsEntity, meta: BangumiSearchMetaEntity) {
        deleteFtsByBangumiId(fts.bangumiId)
        insertFts(fts)
        upsertMeta(meta)
    }

    @Transaction
    fun replaceBatch(
        ftsList: List<BangumiFtsEntity>,
        metaList: List<BangumiSearchMetaEntity>,
    ) {
        require(ftsList.size == metaList.size) {
            "ftsList(${ftsList.size}) and metaList(${metaList.size}) size mismatch"
        }
        for (i in ftsList.indices) {
            deleteFtsByBangumiId(ftsList[i].bangumiId)
            insertFts(ftsList[i])
            upsertMeta(metaList[i])
        }
    }

    @Query("DELETE FROM bangumi_fts")
    fun deleteAllFts()

    @Query("DELETE FROM bangumi_search_meta")
    fun deleteAllMeta()

    @Transaction
    fun clearAll() {
        deleteAllFts()
        deleteAllMeta()
    }
}
