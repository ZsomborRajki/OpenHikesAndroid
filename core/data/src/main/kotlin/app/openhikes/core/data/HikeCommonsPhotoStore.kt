package app.openhikes.core.data

import android.database.SQLException
import androidx.room.withTransaction
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.RouteBlobCodec
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.model.CommonsTrailPhoto
import app.openhikes.core.model.HikeCommonsPhotos
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Writes what Wikimedia Commons answered about a hike's line onto the hike, for
 * [HikeCommonsPhotoSearch].
 *
 * Each photo is copied the way *Add to My Hikes* copies a curated trail's ([CommonsPhotoCopy]):
 * credited, licensed, and never mirrored into the device photo library. Unlike that import, every
 * write first checks, in the same transaction, that the hike still holds the line the search asked
 * along: an edit can land while Commons is being asked, and a photo pinned to a stretch the edit
 * removed, or an answer of none about a line never searched, would be wrong about the hike. A copy
 * also records that Commons answered, in the same transaction, so a question cut short after its
 * first photo is not asked again and cannot bring back photos the hiker deletes.
 */
internal class HikeCommonsPhotoStore @Inject constructor(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val hikePhotoDao: HikePhotoDao,
    private val photoStore: HikePhotoStore,
    private val clock: OpenHikesClock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    /**
     * Copies the staged [photo] onto [hikeId] while it still holds the line at [lineRevision].
     * Returns `true` once the photo is on the hike, including when it already was, and `false`
     * when its file could not be read or written, or the hike changed or went.
     */
    suspend fun addPhoto(
        hikeId: HikeId,
        lineRevision: String,
        photo: CommonsTrailPhoto,
        permits: suspend () -> Boolean
    ): Boolean = withContext(ioDispatcher) {
        val payload = CommonsPhotoCopy.readStaged(photo.localFilePath)
        currentCoroutineContext().ensureActive()
        if (payload == null || !permits() || !writeCatching { holdsLine(hikeId, lineRevision) }) {
            false
        } else {
            // The file and its row land together or not at all, even when the question is
            // withdrawn halfway through; [permits] is asked again as the row commits.
            withContext(NonCancellable) { copy(hikeId, lineRevision, photo, payload, permits) }
        }
    }

    /**
     * Records that Commons answered for [hikeId] with no photos, while it still holds the line at
     * [lineRevision]. Returns whether the answer was kept.
     */
    suspend fun markAnswered(hikeId: HikeId, lineRevision: String, permits: suspend () -> Boolean): Boolean =
        withContext(ioDispatcher) {
            writeCatching {
                database.withTransaction {
                    permits() && holdsLine(hikeId, lineRevision) && hikeDao.markCommonsPhotosAsked(hikeId.value) > 0
                }
            }
        }

    private suspend fun copy(
        hikeId: HikeId,
        lineRevision: String,
        photo: CommonsTrailPhoto,
        payload: StagedCommonsPhoto,
        permits: suspend () -> Boolean
    ): Boolean {
        val photoId = CommonsPhotoCopy.stablePhotoId(hikeId, photo.id)
        val alreadyHeld = writeCatching { hikePhotoDao.getById(photoId) != null }
        if (!alreadyHeld && photoStore.writeOriginal(photoId, payload.bytes, payload.extension).isFailure) {
            return false
        }
        val entity = CommonsPhotoCopy.entity(
            photo = photo,
            photoId = photoId,
            hikeId = hikeId,
            extension = payload.extension,
            listingId = null,
            nowEpochMillis = clock.nowEpochMillis()
        )
        val kept = writeCatching {
            database.withTransaction {
                // The switch turned off since the question went out: nothing more lands, and the
                // hike is not written down as answered.
                if (!holdsLine(hikeId, lineRevision) || !permits()) {
                    false
                } else {
                    if (hikePhotoDao.getById(photoId) == null) hikePhotoDao.insert(entity)
                    // A community trail's save may still owe the hike this very photo.
                    hikePhotoDao.deletePendingCommonsPhoto(hikeId.value, photo.id)
                    hikeDao.markCommonsPhotosAsked(hikeId.value) > 0
                }
            }
        }
        if (!kept && !alreadyHeld && !writeCatching { hikePhotoDao.getById(photoId) != null }) {
            photoStore.deleteFiles(
                HikePhoto(
                    id = photoId,
                    hikeId = hikeId,
                    capturedAtEpochMillis = entity.capturedAtEpochMillis,
                    pathExtension = payload.extension
                )
            )
        }
        return kept
    }

    /** Whether [hikeId] is a finished hike whose line is still the one at [lineRevision]. */
    private suspend fun holdsLine(hikeId: HikeId, lineRevision: String): Boolean {
        val hike = hikeDao.getHikeById(hikeId.value)
        if (hike == null || hike.isRecording) return false
        val route = RouteBlobCodec.decodeChunksOrEmpty(
            hikeDao.getRouteChunks(hikeId.value).sortedBy { it.chunkIndex }.map { it.chunkBlob }
        )
        return HikeCommonsPhotos.lineRevision(route) == lineRevision
    }

    private suspend fun writeCatching(block: suspend () -> Boolean): Boolean = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SQLException) {
        false
    } catch (_: IOException) {
        false
    } catch (_: IllegalStateException) {
        false
    }
}
