package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.backup.LibraryArchiveHikeWriteResult
import app.openhikes.core.common.backup.LibraryArchiveLayout
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveSanitizer
import app.openhikes.core.common.backup.LibraryArchiveWriteResult
import app.openhikes.core.common.backup.LibraryArchiveWriter
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Streams every finished hike in the portable library into one backup within [limits], a hike at
 * a time, so every completed backup satisfies restore bounds without buffering the library.
 */
@Suppress("LongParameterList")
internal class LibraryArchiveExporter(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikeWalkDao: HikeWalkDao,
    private val hikePhotoDao: HikePhotoDao,
    private val photoStore: HikePhotoStore,
    private val clock: OpenHikesClock,
    private val defaultDispatcher: CoroutineDispatcher,
    private val limits: () -> LibraryArchiveLimits = { LibraryArchiveLimits() }
) {
    /** Streams the library into [output], which must be called on an I/O thread, and closes it. */
    suspend fun export(output: OutputStream, onProgress: (completed: Int, total: Int) -> Unit): LibraryBackupOutcome {
        val activeLimits = limits()
        val hikeIds = hikeDao.getAllFinishedHikes().map { it.id }
        if (hikeIds.size > activeLimits.maxHikes) return failed(LibraryBackupFailure.TOO_LARGE)
        onProgress(0, hikeIds.size)
        return LibraryArchiveWriter(output, activeLimits).use { writer ->
            exportToWriter(writer, hikeIds, activeLimits, onProgress)
        }
    }

    private suspend fun exportToWriter(
        writer: LibraryArchiveWriter,
        hikeIds: List<String>,
        activeLimits: LibraryArchiveLimits,
        onProgress: (completed: Int, total: Int) -> Unit
    ): LibraryBackupOutcome {
        var failure = writer.writeManifest(
            LibraryArchiveManifest(createdAtEpochMillis = clock.nowEpochMillis(), hikeCount = hikeIds.size)
        )
        var photosLeftOut = 0
        for ((index, hikeId) in hikeIds.withIndex()) {
            if (failure != null) break
            currentCoroutineContext().ensureActive()
            val snapshot = readSnapshot(hikeId)
            if (snapshot != null) {
                when (val result = writeHike(writer, snapshot, activeLimits)) {
                    is ExportedHike.Written -> photosLeftOut += result.photosLeftOut
                    is ExportedHike.Failed -> failure = result.reason
                }
            }
            if (failure == null) onProgress(index + 1, hikeIds.size)
        }
        val completion = if (failure == null) writer.writeCompletion() else null
        return when {
            failure != null -> failed(failure)
            completion is LibraryArchiveWriteResult.Completed -> LibraryBackupOutcome.BackedUp(
                hikeCount = completion.hikeCount,
                photoCount = completion.photoCount,
                photosLeftOut = photosLeftOut
            )
            completion is LibraryArchiveWriteResult.Failure -> failed(completion.reason)
            else -> failed(LibraryBackupFailure.WRITE_FAILED)
        }
    }

    /** `null` when the hike was deleted after the backup listed it. */
    private suspend fun readSnapshot(hikeId: String): LibraryHikeSnapshot? = database.withTransaction {
        hikeDao.getHikeById(hikeId)?.takeUnless { it.isRecording }?.let { hike ->
            LibraryHikeSnapshot(
                hike = hike,
                routeChunks = hikeDao.getRouteChunks(hikeId),
                originalRouteChunks = hikeDao.getOriginalRouteChunks(hikeId),
                rawRouteChunks = hikeDao.getRawRouteChunks(hikeId),
                places = trailPointDao.getByHikeId(hikeId),
                walks = hikeWalkDao.getByHikeId(hikeId),
                photos = hikePhotoDao.getByHikeId(hikeId),
                pendingCommunityPhotos = hikePhotoDao.getPendingCommonsPhotos(hikeId)
            )
        }
    }

    private sealed interface ExportedHike {
        data class Written(val photosLeftOut: Int) : ExportedHike

        data class Failed(val reason: LibraryBackupFailure) : ExportedHike
    }

    private class PreparedPhotos(
        val originals: Map<String, File>,
        val pathsByPhotoId: Map<String, String>,
        val leftOutCount: Int
    )

    private suspend fun writeHike(
        writer: LibraryArchiveWriter,
        snapshot: LibraryHikeSnapshot,
        activeLimits: LibraryArchiveLimits
    ): ExportedHike {
        val preflight = preflightFailure(snapshot, activeLimits)
        return if (preflight != null) {
            ExportedHike.Failed(preflight)
        } else {
            val prepared = collectPhotos(snapshot.photos, activeLimits.maxPhotoBytes)
            val archived = withContext(defaultDispatcher) { snapshot.toArchivedHike(prepared.pathsByPhotoId) }
            // A photo removed since it was listed keeps its record; only its original is left out.
            when (
                val result = writer.writeHike(archived) { photo ->
                    photo.file?.let(prepared.originals::get)?.let { file ->
                        runCatching { file.inputStream() }.getOrNull()
                    }
                }
            ) {
                is LibraryArchiveHikeWriteResult.Written -> ExportedHike.Written(prepared.leftOutCount)
                is LibraryArchiveHikeWriteResult.Failure -> ExportedHike.Failed(result.reason)
            }
        }
    }

    private fun preflightFailure(
        snapshot: LibraryHikeSnapshot,
        activeLimits: LibraryArchiveLimits
    ): LibraryBackupFailure? = when {
        !LibraryArchiveSanitizer.isSafeId(snapshot.hike.id) -> LibraryBackupFailure.WRITE_FAILED
        snapshot.places.size > activeLimits.maxPlacesPerHike ||
            snapshot.walks.size > activeLimits.maxWalksPerHike ||
            snapshot.photos.size > activeLimits.maxPhotosPerHike ||
            snapshot.pendingCommunityPhotos.size > activeLimits.maxPhotosPerHike ->
            LibraryBackupFailure.TOO_LARGE
        else -> null
    }

    private suspend fun collectPhotos(photos: List<HikePhotoEntity>, maxPhotoBytes: Long): PreparedPhotos {
        val originals = LinkedHashMap<String, File>()
        val paths = HashMap<String, String>()
        var leftOut = 0
        for (entity in photos) {
            val photo = entity.toDomain()
            val file = if (photo.recordsPlaceOnly) null else photoStore.originalFile(photo)
            val tooLarge = file != null && file.length() > maxPhotoBytes
            if (tooLarge) leftOut += 1
            if (file != null && !tooLarge) {
                val path = LibraryArchiveLayout.photoFile(originals.size + 1, photo.pathExtension)
                originals[path] = file
                paths[photo.id] = path
            }
        }
        return PreparedPhotos(originals = originals, pathsByPhotoId = paths, leftOutCount = leftOut)
    }

    private fun failed(reason: LibraryBackupFailure) =
        LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, reason)
}
