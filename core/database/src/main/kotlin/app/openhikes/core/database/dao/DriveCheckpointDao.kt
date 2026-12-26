package app.openhikes.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.openhikes.core.database.entity.DriveCheckpointEntity

@Dao
interface DriveCheckpointDao {
    @Query("SELECT * FROM drive_checkpoints WHERE account_id = :accountId")
    suspend fun forAccount(accountId: String): List<DriveCheckpointEntity>

    @Upsert
    suspend fun save(checkpoint: DriveCheckpointEntity)
}
