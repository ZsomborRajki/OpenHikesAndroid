package app.openhikes.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import app.openhikes.core.database.entity.HealthConnectExportEntity

@Dao
interface HealthConnectExportDao {
    @Query("SELECT * FROM health_connect_export WHERE hike_id = :hikeId LIMIT 1")
    suspend fun getByHikeId(hikeId: String): HealthConnectExportEntity?

    @Query("SELECT * FROM health_connect_export WHERE is_owed = 1")
    suspend fun getOwed(): List<HealthConnectExportEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: HealthConnectExportEntity)

    /** Record possible writes before sending them. A newer filing inherits those targets, never progress. */
    @Query(
        "UPDATE health_connect_export SET was_asked = 1, possible_records = :possible, " +
            "confirmed_records = :confirmed, pending_records = :pending WHERE hike_id = :hikeId AND version = :version"
    )
    suspend fun track(hikeId: String, version: Long, possible: Int, confirmed: Int, pending: Int): Int

    /** Reserve a newer client record version without discarding this revision’s partial progress. */
    @Query(
        "UPDATE health_connect_export SET version = version + 1 " +
            "WHERE hike_id = :hikeId AND version = :version AND is_owed = 1"
    )
    suspend fun advanceVersion(hikeId: String, version: Long): Int

    /** A refused initial insert left no records. Retain the link for future edits without retrying at launch. */
    @Query(
        "UPDATE health_connect_export SET is_owed = 0, possible_records = 0, pending_records = 0 " +
            "WHERE hike_id = :hikeId AND version = :version"
    )
    suspend fun settleFirstRefusal(hikeId: String, version: Long): Int

    /** Settles the filing [version] only, so a newer filing made meanwhile stays owed. */
    @Query("UPDATE health_connect_export SET is_owed = 0 WHERE hike_id = :hikeId AND version = :version")
    suspend fun settle(hikeId: String, version: Long): Int

    /** Forgets the filing [version] only, so a newer filing made meanwhile stays owed. */
    @Query("DELETE FROM health_connect_export WHERE hike_id = :hikeId AND version = :version")
    suspend fun forget(hikeId: String, version: Long): Int

    @Query("UPDATE health_connect_export SET is_owed = 0 WHERE is_owed = 1")
    suspend fun clearOwedForRecovery()

    /**
     * Files a new owed version for [hikeId], newer than any before it even when the clock reads
     * earlier, keeping whether Health Connect was ever asked.
     *
     * @return The filed version.
     */
    @Transaction
    suspend fun fileOwed(hikeId: String, nowEpochMillis: Long): Long {
        val existing = getByHikeId(hikeId)
        val version = maxOf(nowEpochMillis, (existing?.version ?: 0L) + 1L)
        upsert(
            HealthConnectExportEntity(
                hikeId = hikeId,
                version = version,
                isOwed = true,
                wasAsked = existing?.wasAsked ?: false,
                possibleRecords = existing?.possibleRecords ?: 0,
                confirmedRecords = existing?.confirmedRecords ?: 0
            )
        )
        return version
    }
}
