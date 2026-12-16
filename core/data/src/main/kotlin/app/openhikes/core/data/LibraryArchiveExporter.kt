package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.backup.LibraryArchiveLayout
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveWriter
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.model.LibraryBackupOutcome
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Writes every finished hike in the portable library into one backup, a hike at a time: its rows
 * are read in one transaction, mapped off the I/O thread, and streamed out with its photo
 * originals before the next hike is read. Recording drafts are not finished hikes and stay out.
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
    /** The largest original a backup carries: what [LibraryArchiveLimits] lets a restore stage. */
    private val maxPhotoBytes: () -> Long = { LibraryArchiveLimits.STANDARD_MAX_PHOTO_BYTES }
) {
    /** Streams the library into [output], which must be called on an I/O thread, and closes it. */
    suspend fun export(output: OutputStream, onProgress: (completed: Int, total: Int) -> Unit): LibraryBackupOutcome {
        val hikeIds = hikeDao.getAllFinishedHikes().map { it.id }
        onProgress(0, hikeIds.size)
        var hikeCount = 0
        var photoCount = 0
        var oversizedPhotoCount = 0
        var unavailablePhotoCount = 0
        LibraryArchiveWriter(output).use { writer ->
            writer.writeManifest(
                LibraryArchiveManifest(createdAtEpochMillis = clock.nowEpochMillis(), hikeCount = hikeIds.size)
            )
            for ((index, hikeId) in hikeIds.withIndex()) {
                currentCoroutineContext().ensureActive()
                val snapshot = readSnapshot(hikeId)
                if (snapshot != null) {
                    val written = writeHike(writer, snapshot)
                    photoCount += written.photoCount
                    oversizedPhotoCount += written.oversizedPhotoCount
                    unavailablePhotoCount += written.unavailablePhotoCount
                    hikeCount += 1
                }
                onProgress(index + 1, hikeIds.size)
            }
            writer.writeCompletion()
        }
        return LibraryBackupOutcome.BackedUp(
            hikeCount = hikeCount,
            photoCount = photoCount,
            oversizedPhotoCount = oversizedPhotoCount,
            unavailablePhotoCount = unavailablePhotoCount
        )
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

    private class WrittenHike(val photoCount: Int, val oversizedPhotoCount: Int, val unavailablePhotoCount: Int)

    private suspend fun writeHike(writer: LibraryArchiveWriter, snapshot: LibraryHikeSnapshot): WrittenHike {
        val originals = LinkedHashMap<String, File>()
        val paths = HashMap<String, String>()
        var oversized = 0
        var unavailable = 0
        val limitBytes = maxPhotoBytes()
        for (entity in snapshot.photos) {
            val photo = entity.toDomain()
            if (photo.recordsPlaceOnly) continue
            val file = photoStore.originalFile(photo)
            when {
                file == null -> unavailable += 1
                file.length() > limitBytes -> oversized += 1
                else -> {
                    val path = LibraryArchiveLayout.photoFile(originals.size + 1, photo.pathExtension)
                    originals[path] = file
                    paths[photo.id] = path
                }
            }
        }
        val archived = withContext(defaultDispatcher) { snapshot.toArchivedHike(paths) }
        val result = writer.writeHike(archived) { photo ->
            photo.file?.let(originals::get)?.let(::openStreamOrNull)
        }
        return WrittenHike(
            photoCount = result.photoCount,
            oversizedPhotoCount = oversized,
            unavailablePhotoCount = unavailable + result.omittedPhotoCount
        )
    }

    private fun openStreamOrNull(file: File): InputStream? = try {
        file.inputStream()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}
