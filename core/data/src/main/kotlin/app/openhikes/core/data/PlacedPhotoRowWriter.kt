package app.openhikes.core.data

import android.database.SQLException
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import java.io.IOException

/**
 * Writes the row of a picked or discovered photo whose original is already stored, and removes
 * that original whenever the row is not saved under the candidate's own id (a duplicate, a stale
 * pin, a failure). A row pinned against a route plan is written only through
 * [HikePhotoSearchPlanLoader.insertIfUnchanged], so a route, pause or walk edit committed after
 * the plan was read is never saved with the old pin.
 */
internal class PlacedPhotoRowWriter(
    private val hikeDao: HikeDao,
    private val hikePhotoDao: HikePhotoDao,
    private val photoStore: HikePhotoStore,
    private val searchPlanLoader: HikePhotoSearchPlanLoader
) {
    /**
     * Inserts a picked [candidate], answering the photo that already holds its asset through
     * [findExisting]; returns null when the plan with [planFingerprint] went stale, keeping the
     * original so the caller can place the photo again.
     */
    suspend fun commitPicked(
        hikeId: HikeId,
        candidate: HikePhoto,
        planFingerprint: Long?,
        findExisting: suspend () -> HikePhoto?
    ): Result<HikePhoto>? = try {
        val insert: suspend () -> Result<HikePhoto> = {
            if (hikePhotoDao.insert(candidate.toEntity()) != -1L) {
                Result.success(candidate)
            } else {
                findExisting()?.let { Result.success(it) }
                    ?: Result.failure(IOException("Duplicate photo conflict for ${candidate.id}"))
            }
        }
        val outcome = when {
            planFingerprint != null -> searchPlanLoader.insertIfUnchanged(hikeId, planFingerprint, insert)
            hikeDao.getHikeById(hikeId.value) == null ->
                Result.failure(NoSuchElementException("Hike not found: ${hikeId.value}"))
            else -> insert()
        }
        if (outcome != null && outcome.getOrNull()?.id != candidate.id) photoStore.deleteFiles(candidate)
        outcome
    } catch (error: SQLException) {
        photoStore.deleteFiles(candidate)
        Result.failure(error)
    }

    /**
     * Inserts a discovered [candidate] only while the hike's placement fingerprint is still
     * [expectedFingerprint]; answers null when it changed, so discovery asks again, or the photo
     * already holding the asset.
     */
    suspend fun commitDiscovered(hikeId: HikeId, candidate: HikePhoto, expectedFingerprint: Long): Result<HikePhoto?> =
        try {
            val inserted = searchPlanLoader.insertIfUnchanged(hikeId, expectedFingerprint) {
                if (hikePhotoDao.insert(candidate.toEntity()) != -1L) {
                    DiscoveredInsert(candidate)
                } else {
                    DiscoveredInsert(
                        candidate.assetLocalIdentifier?.let {
                            hikePhotoDao.findByHikeAndAssetId(hikeId.value, it)?.toDomain()
                        }
                    )
                }
            }
            if (inserted?.photo?.id != candidate.id) photoStore.deleteFiles(candidate)
            Result.success(inserted?.photo)
        } catch (error: SQLException) {
            photoStore.deleteFiles(candidate)
            Result.failure(error)
        }

    /** Wraps the nullable insert answer, since a null from the guarded transaction means a stale pin. */
    private class DiscoveredInsert(val photo: HikePhoto?)
}
