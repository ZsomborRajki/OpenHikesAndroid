package app.openhikes.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.PendingCommonsPhotoEntity
import kotlinx.coroutines.flow.Flow

@Dao
@Suppress("TooManyFunctions")
interface HikePhotoDao {
    @Query("SELECT * FROM hike_photos WHERE hike_id = :hikeId ORDER BY captured_at_epoch_millis ASC, id ASC")
    fun observeByHikeId(hikeId: String): Flow<List<HikePhotoEntity>>

    @Query("SELECT * FROM hike_photos WHERE hike_id = :hikeId ORDER BY captured_at_epoch_millis ASC, id ASC")
    suspend fun getByHikeId(hikeId: String): List<HikePhotoEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM hike_photos WHERE hike_id = :hikeId)")
    suspend fun hasPhotos(hikeId: String): Boolean

    @Query("SELECT * FROM hike_photos")
    suspend fun getAll(): List<HikePhotoEntity>

    @Query("SELECT * FROM hike_photos WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): HikePhotoEntity?

    @Query(
        """
        SELECT * FROM hike_photos
        WHERE hike_id = :hikeId AND asset_local_identifier = :assetLocalIdentifier
        LIMIT 1
        """
    )
    suspend fun findByHikeAndAssetId(hikeId: String, assetLocalIdentifier: String): HikePhotoEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(photo: HikePhotoEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(photos: List<HikePhotoEntity>)

    @Query("UPDATE hike_photos SET place_id = :placeId WHERE hike_id = :hikeId AND id = :photoId")
    suspend fun updatePlaceId(hikeId: String, photoId: String, placeId: String?): Int

    @Query("UPDATE hike_photos SET path_extension = :pathExtension WHERE hike_id = :hikeId AND id = :photoId")
    suspend fun updatePathExtension(hikeId: String, photoId: String, pathExtension: String): Int

    @Query("UPDATE hike_photos SET place_id = NULL WHERE hike_id = :hikeId AND place_id = :placeId")
    suspend fun unfileFromPlace(hikeId: String, placeId: String): Int

    @Query(
        """
        UPDATE hike_photos
        SET asset_local_identifier = :assetLocalIdentifier,
            place_id = :placeId,
            latitude = :latitude,
            longitude = :longitude,
            match_evidence_id = :matchEvidenceId,
            sent_to_community_at_epoch_millis = :sentToCommunityAtEpochMillis
        WHERE hike_id = :hikeId AND id = :photoId
        """
    )
    @Suppress("LongParameterList")
    suspend fun linkMirroredAsset(
        hikeId: String,
        photoId: String,
        assetLocalIdentifier: String,
        placeId: String?,
        latitude: Double?,
        longitude: Double?,
        matchEvidenceId: String?,
        sentToCommunityAtEpochMillis: Long?
    ): Int

    @Query("DELETE FROM hike_photos WHERE hike_id = :hikeId AND id = :photoId")
    suspend fun deleteById(hikeId: String, photoId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPendingCommonsPhotos(photos: List<PendingCommonsPhotoEntity>)

    @Query(
        """
        SELECT * FROM hike_pending_commons_photos
        WHERE hike_id = :hikeId
        ORDER BY distance_along_route_meters IS NULL, distance_along_route_meters ASC, page_id ASC
        """
    )
    suspend fun getPendingCommonsPhotos(hikeId: String): List<PendingCommonsPhotoEntity>

    @Query("SELECT COUNT(*) FROM hike_pending_commons_photos WHERE hike_id = :hikeId")
    suspend fun countPendingCommonsPhotos(hikeId: String): Int

    @Query("SELECT COUNT(*) FROM hike_pending_commons_photos WHERE hike_id = :hikeId")
    fun observePendingCommonsPhotoCount(hikeId: String): Flow<Int>

    @Query("DELETE FROM hike_pending_commons_photos WHERE hike_id = :hikeId AND commons_id = :commonsId")
    suspend fun deletePendingCommonsPhoto(hikeId: String, commonsId: String): Int
}
