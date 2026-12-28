package app.openhikes.core.database.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.HikeWalkEntity
import app.openhikes.core.database.entity.TrailPointEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HikeWalkDao {
    @Transaction
    @Query("SELECT * FROM hike_walks WHERE id = :walkId AND hike_id = :hikeId")
    fun observeWalkWithHike(hikeId: String, walkId: String): Flow<WalkWithHikeRow?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(walk: HikeWalkEntity)

    @Query("SELECT * FROM hike_walks WHERE id = :walkId LIMIT 1")
    fun observeById(walkId: String): Flow<HikeWalkEntity?>

    @Query("SELECT * FROM hike_walks WHERE id = :walkId LIMIT 1")
    suspend fun getById(walkId: String): HikeWalkEntity?

    @Query("SELECT * FROM hike_walks ORDER BY started_at_epoch_millis DESC")
    suspend fun getAllWalks(): List<HikeWalkEntity>

    @Query("SELECT hike_id AS hike_id, COUNT(*) AS walk_count FROM hike_walks GROUP BY hike_id")
    fun observeWalkCounts(): Flow<List<HikeWalkCountRow>>

    @Query("SELECT COUNT(*) FROM hike_walks")
    fun observeTotalWalkCount(): Flow<Int>

    @Query("SELECT * FROM hike_walks WHERE hike_id = :hikeId ORDER BY started_at_epoch_millis DESC")
    fun observeByHikeId(hikeId: String): Flow<List<HikeWalkEntity>>

    @Query("SELECT * FROM hike_walks WHERE hike_id = :hikeId ORDER BY started_at_epoch_millis DESC")
    suspend fun getByHikeId(hikeId: String): List<HikeWalkEntity>

    @Query("DELETE FROM hike_walks WHERE id = :walkId")
    suspend fun deleteById(walkId: String): Int

    @Query("DELETE FROM hike_walks WHERE hike_id = :hikeId")
    suspend fun deleteByHikeId(hikeId: String): Int
}

data class WalkWithHikeRow(
    @Embedded val walk: HikeWalkEntity,
    @Relation(parentColumn = "hike_id", entityColumn = "id")
    val hike: HikeEntity,
    @Relation(parentColumn = "hike_id", entityColumn = "hike_id")
    val routeChunks: List<HikeRouteChunkEntity>,
    @Relation(parentColumn = "hike_id", entityColumn = "hike_id")
    val places: List<TrailPointEntity>,
    @Relation(parentColumn = "hike_id", entityColumn = "hike_id")
    val photos: List<HikePhotoEntity>
)
