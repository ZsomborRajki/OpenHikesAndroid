package app.openhikes.core.data

import android.database.SQLException
import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Mirrors an already-committed camera capture to the system Photos library and links the returned
 * gallery identity onto the surviving Room row in a single transaction, deduplicating any gallery
 * copy imported during the wait without ever failing the primary capture or swallowing cancellation.
 */
internal class MirroredCameraPhotoLinker(
    private val database: OpenHikesDatabase,
    private val trailPointDao: TrailPointDao,
    private val hikePhotoDao: HikePhotoDao,
    private val photoStore: HikePhotoStore,
    private val photoLibraryMirror: PhotoLibraryMirror
) {
    suspend fun mirrorAndLinkBestEffort(photo: HikePhoto, writtenFile: File): HikePhoto? =
        readCapturedBytesOrNull(writtenFile)
            ?.let { bytes -> saveToGalleryBestEffort(photo, bytes) }
            ?.let { assetId -> linkMirroredAssetBestEffort(photo, assetId) }

    private fun readCapturedBytesOrNull(writtenFile: File): ByteArray? = try {
        writtenFile.readBytes()
    } catch (_: IOException) {
        null
    }

    private suspend fun saveToGalleryBestEffort(photo: HikePhoto, bytes: ByteArray): String? {
        val saved = try {
            photoLibraryMirror.saveCameraPhoto(
                jpegBytes = bytes,
                capturedAtEpochMillis = photo.capturedAtEpochMillis,
                coordinate = photo.coordinate
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            Result.failure(error)
        } catch (error: SecurityException) {
            Result.failure(error)
        } catch (error: IllegalStateException) {
            Result.failure(error)
        } catch (error: IllegalArgumentException) {
            Result.failure(error)
        } catch (error: SQLException) {
            // A provider failure such as SQLiteFullException from MediaStore's insert.
            Result.failure(error)
        }
        (saved.exceptionOrNull() as? CancellationException)?.let { throw it }
        return saved.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private suspend fun linkMirroredAssetBestEffort(photo: HikePhoto, mirroredAssetId: String): HikePhoto? = try {
        linkOrDeduplicateMirroredAsset(photo, mirroredAssetId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SQLiteConstraintException) {
        retryLinkMirroredAsset(photo, mirroredAssetId)
    } catch (_: SQLException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    private suspend fun retryLinkMirroredAsset(photo: HikePhoto, mirroredAssetId: String): HikePhoto? = try {
        linkOrDeduplicateMirroredAsset(photo, mirroredAssetId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SQLException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    /**
     * Runs the transaction and the release of a removed duplicate's files as one non-cancellable
     * step, so a cancellation arriving while Room hands back a committed result never leaves the
     * deleted row's files behind; the caller's cancellation is still honored right after.
     */
    private suspend fun linkOrDeduplicateMirroredAsset(photo: HikePhoto, mirroredAssetId: String): HikePhoto? {
        currentCoroutineContext().ensureActive()
        val linked = withContext(NonCancellable) {
            val outcome = commitMirroredAssetLink(photo, mirroredAssetId) ?: return@withContext null
            outcome.removedDuplicate?.let { photoStore.deleteFiles(it) }
            outcome.linkedPhoto
        }
        currentCoroutineContext().ensureActive()
        return linked
    }

    private suspend fun commitMirroredAssetLink(photo: HikePhoto, mirroredAssetId: String): MirroredAssetLinkOutcome? {
        val hikeIdValue = photo.hikeId.value
        return database.withTransaction {
            val currentCapture = hikePhotoDao.getById(photo.id)
                ?.takeIf { it.hikeId == hikeIdValue }
                ?: return@withTransaction null
            val duplicate = hikePhotoDao.findByHikeAndAssetId(hikeIdValue, mirroredAssetId)
                ?.takeIf { it.hikeId == hikeIdValue && it.id != currentCapture.id }
            val merged = mergeMirroredMetadata(photo.hikeId, currentCapture, duplicate, mirroredAssetId)

            val removedDuplicate = if (duplicate != null) {
                val deletedRows = hikePhotoDao.deleteById(hikeIdValue, duplicate.id)
                check(deletedRows == 1) {
                    "Expected to remove duplicate photo ${duplicate.id}, deleted $deletedRows"
                }
                duplicate.toDomain()
            } else {
                null
            }

            val updatedRows = hikePhotoDao.linkMirroredAsset(
                hikeId = hikeIdValue,
                photoId = currentCapture.id,
                assetLocalIdentifier = mirroredAssetId,
                placeId = merged.placeId,
                latitude = merged.latitude,
                longitude = merged.longitude,
                matchEvidenceId = merged.matchEvidenceId,
                sentToCommunityAtEpochMillis = merged.sentToCommunityAtEpochMillis
            )
            check(updatedRows == 1) {
                "Failed to link mirrored asset to photo ${currentCapture.id}: updated $updatedRows rows"
            }

            MirroredAssetLinkOutcome(linkedPhoto = merged.toDomain(), removedDuplicate = removedDuplicate)
        }
    }

    private suspend fun mergeMirroredMetadata(
        hikeId: HikeId,
        currentCapture: HikePhotoEntity,
        duplicate: HikePhotoEntity?,
        mirroredAssetId: String
    ): HikePhotoEntity {
        val mergedPlaceId = resolveExistingPlaceId(hikeId, currentCapture.placeId)
            ?: resolveExistingPlaceId(hikeId, duplicate?.placeId)
        val captureHasCoordinate = currentCapture.latitude != null && currentCapture.longitude != null
        val useDuplicateCoordinate = !captureHasCoordinate &&
            duplicate?.latitude != null &&
            duplicate.longitude != null
        val mergedLatitude = if (useDuplicateCoordinate) duplicate.latitude else currentCapture.latitude
        val mergedLongitude = if (useDuplicateCoordinate) duplicate.longitude else currentCapture.longitude
        val mergedMatchEvidenceId = if (useDuplicateCoordinate) {
            currentCapture.matchEvidenceId ?: duplicate.matchEvidenceId
        } else {
            currentCapture.matchEvidenceId
        }
        return currentCapture.copy(
            assetLocalIdentifier = mirroredAssetId,
            placeId = mergedPlaceId,
            latitude = mergedLatitude,
            longitude = mergedLongitude,
            matchEvidenceId = mergedMatchEvidenceId,
            sentToCommunityAtEpochMillis = currentCapture.sentToCommunityAtEpochMillis
                ?: duplicate?.sentToCommunityAtEpochMillis
        )
    }

    private suspend fun resolveExistingPlaceId(hikeId: HikeId, placeId: String?): String? {
        val id = placeId?.takeIf { it.isNotBlank() } ?: return null
        val entity = trailPointDao.getById(id)
        return if (entity != null && entity.hikeId == hikeId.value) id else null
    }

    private data class MirroredAssetLinkOutcome(val linkedPhoto: HikePhoto, val removedDuplicate: HikePhoto?)
}
