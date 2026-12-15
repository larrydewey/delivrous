package dev.delivrous.core.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SourceDao {
    @Query("SELECT * FROM sources ORDER BY added_at")
    fun observeAll(): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources")
    suspend fun all(): List<SourceEntity>

    @Query("SELECT * FROM sources WHERE id = :id")
    fun observe(id: Long): Flow<SourceEntity?>

    @Query("SELECT * FROM sources WHERE id = :id")
    suspend fun get(id: Long): SourceEntity?

    @Query("SELECT * FROM sources WHERE kind = :kind AND base_url = :baseUrl")
    suspend fun find(kind: dev.delivrous.core.model.SourceKind, baseUrl: String): SourceEntity?

    @Insert
    suspend fun insert(source: SourceEntity): Long

    @Delete
    suspend fun delete(source: SourceEntity)
}

@Dao
interface AppDao {
    @Query("SELECT * FROM apps ORDER BY name COLLATE NOCASE")
    fun observeAll(): Flow<List<AppEntity>>

    @Query("SELECT * FROM apps ORDER BY name COLLATE NOCASE")
    suspend fun all(): List<AppEntity>

    @Query("SELECT * FROM apps WHERE package_name = :packageName")
    fun observe(packageName: String): Flow<AppEntity?>

    @Query("SELECT * FROM apps WHERE package_name = :packageName")
    suspend fun get(packageName: String): AppEntity?

    @Upsert
    suspend fun upsert(app: AppEntity)

    @Query("DELETE FROM apps WHERE package_name = :packageName")
    suspend fun delete(packageName: String)

    @Query("SELECT COUNT(*) FROM apps WHERE source_id = :sourceId")
    suspend fun countForSource(sourceId: Long): Int
}

@Dao
interface PinDao {
    @Query("SELECT * FROM pins WHERE package_name = :packageName")
    suspend fun forApp(packageName: String): List<PinEntity>

    /** Replaces an app's pin in one step, for a first install or a proven key rotation. */
    @Transaction
    suspend fun replace(packageName: String, pins: List<PinEntity>) {
        clear(packageName)
        insertAll(pins)
    }

    @Query("DELETE FROM pins WHERE package_name = :packageName")
    suspend fun clear(packageName: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(pins: List<PinEntity>)
}

@Dao
interface ReleaseDao {
    @Query("SELECT * FROM releases WHERE package_name = :packageName ORDER BY published_at DESC")
    fun observeForApp(packageName: String): Flow<List<ReleaseEntity>>

    @Query("SELECT * FROM assets WHERE package_name = :packageName AND tag = :tag")
    suspend fun assets(packageName: String, tag: String): List<AssetEntity>

    @Transaction
    suspend fun replace(release: ReleaseEntity, assets: List<AssetEntity>) {
        upsert(release)
        clearAssets(release.packageName, release.tag)
        insertAssets(assets)
    }

    @Upsert
    suspend fun upsert(release: ReleaseEntity)

    @Query("DELETE FROM assets WHERE package_name = :packageName AND tag = :tag")
    suspend fun clearAssets(packageName: String, tag: String)

    @Insert
    suspend fun insertAssets(assets: List<AssetEntity>)
}

@Dao
interface QueueDao {
    @Query("SELECT * FROM queue ORDER BY position")
    fun observe(): Flow<List<QueueEntity>>

    @Query("SELECT * FROM queue ORDER BY position")
    suspend fun all(): List<QueueEntity>

    @Query("SELECT COALESCE(MAX(position) + 1, 0) FROM queue")
    suspend fun nextPosition(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: QueueEntity): Long

    @Upsert
    suspend fun update(entry: QueueEntity)

    @Query("DELETE FROM queue WHERE id = :id")
    suspend fun remove(id: Long)

    /** Moves one entry to [toIndex] and renumbers the rest, as a drag in the queue does. */
    @Transaction
    suspend fun move(id: Long, toIndex: Int) {
        val list = all().toMutableList()
        val from = list.indexOfFirst { it.id == id }
        if (from < 0) return
        val item = list.removeAt(from)
        list.add(toIndex.coerceIn(0, list.size), item)
        list.forEachIndexed { i, e -> if (e.position != i) update(e.copy(position = i)) }
    }
}

@Dao
interface EtagDao {
    @Query("SELECT * FROM etag_cache WHERE `key` = :key")
    suspend fun get(key: String): EtagEntity?

    @Upsert
    suspend fun put(entry: EtagEntity)
}
