package app.openhikes.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikeOriginalRouteChunkEntity
import app.openhikes.core.database.entity.HikeRawRouteChunkEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import kotlinx.coroutines.flow.Flow

@Dao
@Suppress("TooManyFunctions")
interface HikeDao {
    @Query("SELECT * FROM hikes WHERE is_recording = 0 ORDER BY date_epoch_millis DESC, id ASC")
    fun observeAllHikes(): Flow<List<HikeEntity>>

    @Query("SELECT * FROM hikes WHERE is_recording = 0 ORDER BY date_epoch_millis DESC, id ASC")
    suspend fun getAllFinishedHikes(): List<HikeEntity>

    @Query("SELECT id FROM hikes WHERE is_recording = 1")
    suspend fun getRecordingHikeIds(): List<String>

    @Transaction
    @Query("SELECT * FROM hikes WHERE id = :hikeId LIMIT 1")
    fun observeHikeWithRoute(hikeId: String): Flow<HikeWithRouteRow?>

    /** The name the hiker sees, as `Hike.displayTitle` words it, without the route. */
    @Query("SELECT COALESCE(NULLIF(custom_name, ''), title) FROM hikes WHERE id = :hikeId")
    fun observeDisplayTitle(hikeId: String): Flow<String?>

    @Query("SELECT * FROM hikes WHERE id = :hikeId LIMIT 1")
    suspend fun getHikeById(hikeId: String): HikeEntity?

    @Query(
        """
        SELECT * FROM hikes
        WHERE imported_from_listing_id = :listingId AND is_recording = 0
        ORDER BY date_epoch_millis DESC, id ASC
        LIMIT 1
        """
    )
    suspend fun getHikeByImportedListingId(listingId: String): HikeEntity?

    /** The hike itself also counts for imports made before receipts were written in Room. */
    @Query(
        """
        SELECT EXISTS(SELECT 1 FROM watch_walk_receipts WHERE hike_id = :hikeId)
            OR EXISTS(SELECT 1 FROM hikes WHERE id = :hikeId)
        """
    )
    suspend fun hasStoredWatchWalk(hikeId: String): Boolean

    @Query("INSERT INTO watch_walk_receipts (hike_id) VALUES (:hikeId)")
    suspend fun recordWatchWalk(hikeId: String)

    @Query("SELECT COUNT(*) FROM hikes")
    suspend fun getHikeCount(): Int

    @Query("SELECT COUNT(*) FROM hike_route_chunks")
    fun observeRouteChunkCount(): Flow<Int>

    @Query(
        """
        SELECT id, title, custom_name, date_epoch_millis, distance_meters, imported_from_listing_id
        FROM hikes WHERE is_recording = 0 ORDER BY id ASC
        """
    )
    fun observeLibraryHikeKeys(): Flow<List<LibraryHikeKeyRow>>

    /**
     * What tells two versions of a finished hike's trail apart, read from its row alone: every route edit
     * writes the line's new revision there. A record that is not JSON has none.
     */
    @Query(
        """
        SELECT id, COALESCE(NULLIF(custom_name, ''), title) AS title, distance_meters, route_point_count,
               CASE WHEN json_valid(route_edit_json) THEN json_extract(route_edit_json, '$.lineRevision') END
                   AS line_revision
        FROM hikes WHERE is_recording = 0
        """
    )
    fun observeTrailVersions(): Flow<List<TrailVersionRow>>

    /**
     * How every finished hike with a route is drawn, newest first, and how long that route is stored:
     * never the route itself, which [getRouteChunksOf] reads. Asked again when a route changes too.
     * The length is a subquery because a join that is grouped has SQLite sort the routes themselves,
     * and on Android that sort is held in memory, with the whole library in it.
     */
    @Query(
        """
        SELECT h.id AS hike_id,
               (SELECT SUM(LENGTH(c.chunk_blob)) FROM hike_route_chunks c WHERE c.hike_id = h.id) AS route_bytes,
               h.tint_hex AS tint_hex,
               h.route_border_hex AS route_border_hex,
               h.route_width_dp AS route_width_dp,
               h.route_line_pattern_id AS route_line_pattern_id
        FROM hikes h
        WHERE h.is_recording = 0
          AND EXISTS (SELECT 1 FROM hike_route_chunks c WHERE c.hike_id = h.id)
        ORDER BY h.date_epoch_millis DESC, h.id ASC
        """
    )
    fun observeMapRouteLooks(): Flow<List<HikeMapRouteLookRow>>

    /** One hike's look and its route: empty when it is deleted, or still being recorded. */
    @Query(
        """
        SELECT h.id AS hike_id,
               c.chunk_index AS chunk_index,
               c.chunk_blob AS chunk_blob,
               h.tint_hex AS tint_hex,
               h.route_border_hex AS route_border_hex,
               h.route_width_dp AS route_width_dp,
               h.route_line_pattern_id AS route_line_pattern_id
        FROM hikes h
        INNER JOIN hike_route_chunks c ON h.id = c.hike_id
        WHERE h.id = :hikeId AND h.is_recording = 0
        ORDER BY c.chunk_index ASC
        """
    )
    fun observeMapRouteChunks(hikeId: String): Flow<List<HikeMapRouteChunkRow>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHike(hike: HikeEntity)

    @Update
    suspend fun updateHike(hike: HikeEntity): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRouteChunks(chunks: List<HikeRouteChunkEntity>)

    @Transaction
    suspend fun insertHikeWithRoute(hike: HikeEntity, routeChunks: List<HikeRouteChunkEntity>) {
        insertHike(hike)
        if (routeChunks.isNotEmpty()) {
            insertRouteChunks(routeChunks)
        }
    }

    @Query("SELECT * FROM hike_route_chunks WHERE hike_id = :hikeId ORDER BY chunk_index ASC")
    suspend fun getRouteChunks(hikeId: String): List<HikeRouteChunkEntity>

    /** The routes of [hikeIds] in one answer, so the caller bounds how much it asks for at once. */
    @Query("SELECT * FROM hike_route_chunks WHERE hike_id IN (:hikeIds) ORDER BY hike_id ASC, chunk_index ASC")
    suspend fun getRouteChunksOf(hikeIds: List<String>): List<HikeRouteChunkEntity>

    @Query("DELETE FROM hike_route_chunks WHERE hike_id = :hikeId")
    suspend fun deleteRouteChunks(hikeId: String): Int

    /**
     * Updates an existing hike row in place (falling back to insert when absent) and replaces
     * only its active `hike_route_chunks`. Using [updateHike] instead of `INSERT OR REPLACE`
     * avoids firing `ON DELETE CASCADE` on `hike_original_route_chunks`, `hike_walks`, and
     * `trail_points`.
     */
    @Transaction
    suspend fun replaceHikeWithRoute(hike: HikeEntity, routeChunks: List<HikeRouteChunkEntity>) {
        if (updateHike(hike) == 0) {
            insertHike(hike)
        }
        deleteRouteChunks(hike.id)
        if (routeChunks.isNotEmpty()) {
            insertRouteChunks(routeChunks)
        }
    }

    /**
     * Updates an already-existing hike row in place and replaces only its active `hike_route_chunks`.
     * Returns `false` without inserting anything if the hike was deleted concurrently.
     */
    @Transaction
    suspend fun updateExistingHikeWithRoute(hike: HikeEntity, routeChunks: List<HikeRouteChunkEntity>): Boolean {
        if (updateHike(hike) == 0) return false
        deleteRouteChunks(hike.id)
        if (routeChunks.isNotEmpty()) {
            insertRouteChunks(routeChunks)
        }
        return true
    }

    @Query("UPDATE hikes SET custom_name = :customName WHERE id = :hikeId")
    suspend fun updateCustomName(hikeId: String, customName: String?): Int

    @Query("UPDATE hikes SET auto_follow_enabled = :enabled WHERE id = :hikeId")
    suspend fun updateAutoFollowEnabled(hikeId: String, enabled: Boolean): Int

    @Query(
        """
        UPDATE hikes
        SET tint_hex = :tintHex,
            route_border_hex = :routeBorderHex,
            route_width_dp = :routeWidthDp,
            route_line_pattern_id = :routeLinePatternId
        WHERE id = :hikeId
        """
    )
    suspend fun updateRouteStyle(
        hikeId: String,
        tintHex: String,
        routeBorderHex: String,
        routeWidthDp: Double,
        routeLinePatternId: String
    ): Int

    @Query(
        """
        UPDATE hikes
        SET surface_meters_json = :surfaceMetersJson,
            difficulty_meters_json = :difficultyMetersJson
        WHERE id = :hikeId
        """
    )
    suspend fun updateTrailBreakdowns(hikeId: String, surfaceMetersJson: String?, difficultyMetersJson: String?): Int

    @Query("UPDATE hikes SET commons_photos_asked = 1 WHERE id = :hikeId")
    suspend fun markCommonsPhotosAsked(hikeId: String): Int

    @Query("SELECT * FROM hike_original_route_chunks WHERE hike_id = :hikeId ORDER BY chunk_index ASC")
    suspend fun getOriginalRouteChunks(hikeId: String): List<HikeOriginalRouteChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOriginalRouteChunks(chunks: List<HikeOriginalRouteChunkEntity>)

    @Query("DELETE FROM hike_original_route_chunks WHERE hike_id = :hikeId")
    suspend fun deleteOriginalRouteChunks(hikeId: String): Int

    @Transaction
    suspend fun replaceOriginalRouteChunks(hikeId: String, chunks: List<HikeOriginalRouteChunkEntity>) {
        deleteOriginalRouteChunks(hikeId)
        if (chunks.isNotEmpty()) {
            insertOriginalRouteChunks(chunks)
        }
    }

    @Query("SELECT * FROM hike_raw_route_chunks WHERE hike_id = :hikeId ORDER BY chunk_index ASC")
    suspend fun getRawRouteChunks(hikeId: String): List<HikeRawRouteChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRawRouteChunks(chunks: List<HikeRawRouteChunkEntity>)

    @Query("DELETE FROM hike_raw_route_chunks WHERE hike_id = :hikeId")
    suspend fun deleteRawRouteChunks(hikeId: String): Int

    @Transaction
    suspend fun replaceRawRouteChunks(hikeId: String, chunks: List<HikeRawRouteChunkEntity>) {
        deleteRawRouteChunks(hikeId)
        if (chunks.isNotEmpty()) {
            insertRawRouteChunks(chunks)
        }
    }

    @Query("DELETE FROM hikes WHERE id = :hikeId")
    suspend fun deleteHikeById(hikeId: String): Int
}
