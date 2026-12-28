package app.openhikes.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import app.openhikes.core.database.entity.HikeLinkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HikeLinkDao {
    @Query("SELECT EXISTS(SELECT 1 FROM hike_links WHERE hike_id = :hikeId AND is_confirmed = 1)")
    fun observeHasLinks(hikeId: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM hike_links WHERE is_stopping = 1)")
    fun observePendingStops(): Flow<Boolean>

    @Query("SELECT * FROM hike_links ORDER BY created_at DESC")
    suspend fun getAll(): List<HikeLinkEntity>

    @Query("SELECT * FROM hike_links WHERE hike_id = :hikeId ORDER BY created_at DESC")
    suspend fun getByHikeId(hikeId: String): List<HikeLinkEntity>

    @Insert
    suspend fun insert(link: HikeLinkEntity)

    @Query("UPDATE hike_links SET is_confirmed = 1 WHERE link_key = :linkKey")
    suspend fun confirm(linkKey: String)

    @Query("UPDATE hike_links SET is_stopping = 1 WHERE link_key = :linkKey")
    suspend fun markStopping(linkKey: String)

    @Query("UPDATE hike_links SET is_stopping = 1 WHERE hike_id = :hikeId")
    suspend fun markHikeStopping(hikeId: String)

    @Query("DELETE FROM hike_links WHERE link_key = :linkKey")
    suspend fun forget(linkKey: String)
}
