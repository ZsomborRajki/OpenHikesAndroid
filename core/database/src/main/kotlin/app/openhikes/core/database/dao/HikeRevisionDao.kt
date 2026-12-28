package app.openhikes.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import app.openhikes.core.database.entity.HikeRevisionEntity

@Dao
interface HikeRevisionDao {
    /** Include every finished hike, even those never tracked. A recording never participates. */
    @Query(
        """
        SELECT h.id AS hike_id, COALESCE(r.revision, '') AS revision, 0 AS deleted, r.applied_revision
        FROM hikes h LEFT JOIN hike_revisions r ON r.hike_id = h.id WHERE h.is_recording = 0
        UNION ALL
        SELECT hike_id, revision, deleted, applied_revision FROM hike_revisions WHERE deleted = 1
        """
    )
    suspend fun all(): List<HikeRevisionEntity>

    /** Receipts for remote deletions observed without ever storing the hike. */
    @Query("SELECT * FROM hike_revisions WHERE deleted = 0 AND hike_id NOT IN (SELECT id FROM hikes)")
    suspend fun remoteDeletions(): List<HikeRevisionEntity>

    @Query("SELECT * FROM hike_revisions WHERE hike_id = :id")
    suspend fun get(id: String): HikeRevisionEntity?

    @Query("UPDATE hike_revisions SET revision = :token, applied_revision = :receipt WHERE hike_id = :id")
    suspend fun markApplied(id: String, token: String, receipt: String): Int

    @Query("UPDATE hike_revisions SET applied_revision = :receipt WHERE hike_id = :id")
    suspend fun rememberSync(id: String, receipt: String)

    @Query("INSERT OR IGNORE INTO hike_revisions (hike_id, revision, deleted) VALUES (:id, hex(randomblob(16)), 0)")
    suspend fun track(id: String)
}
