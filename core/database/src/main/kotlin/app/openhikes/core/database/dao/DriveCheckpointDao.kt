package app.openhikes.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.openhikes.core.database.entity.DriveCheckpointEntity
import app.openhikes.core.database.entity.PendingDriveCheckpoint

@Dao
interface DriveCheckpointDao {
    @Query("SELECT * FROM drive_checkpoints WHERE account_id = :accountId")
    suspend fun forAccount(accountId: String): List<DriveCheckpointEntity>

    @Query("SELECT * FROM pending_drive_checkpoints")
    suspend fun pending(): List<PendingDriveCheckpoint>

    @Upsert
    suspend fun prepare(pending: PendingDriveCheckpoint)

    @Query("DELETE FROM pending_drive_checkpoints WHERE account_id = :accountId AND hike_id = :hikeId")
    suspend fun clear(accountId: String, hikeId: String)

    @Query("SELECT DISTINCT account_id FROM drive_checkpoints")
    suspend fun accounts(): List<String>

    @Query("DELETE FROM drive_checkpoints WHERE account_id = :accountId")
    suspend fun clearForRecovery(accountId: String)

    @Query("DELETE FROM pending_drive_checkpoints")
    suspend fun clearPendingForRecovery()

    @Upsert
    suspend fun save(checkpoint: DriveCheckpointEntity)
}
