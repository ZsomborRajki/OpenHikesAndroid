package app.openhikes.core.data

import android.database.SQLException
import androidx.room.withTransaction
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.common.photos.HikePhotoArchiveBuilder
import app.openhikes.core.common.photos.PreparedHikeArchive
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.database.entity.HikePhotoEntity
import app.openhikes.core.database.entity.HikeRouteChunkEntity
import app.openhikes.core.database.entity.TrailPointEntity
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeExportFormat
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Writes a hike out of the library: its GPX file or its ZIP with photos, for a file the hiker picks
 * or for Android's share sheet. Each export reads one version of the hike and checks that its line is
 * whole before anything is written, so a damaged or half-read route never reaches a file.
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class HikeExportStore(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikePhotoDao: HikePhotoDao,
    private val photoStore: HikePhotoStore,
    private val photoFileIo: PhotoFileIo,
    private val gpxSaveSnapshots: GpxSaveSnapshotStore,
    private val shareFiles: ShareFileStore,
    private val stagingManager: PhotoStagingManager,
    private val archiveLimits: () -> HikeArchiveLimits,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher
) {
    /** One save stages at a time: its archive can take as much room as all of a hike's photos. */
    private val archiveStagingLock = Mutex()

    suspend fun prepareGpxSave(hikeId: HikeId, requestId: String): Result<PreparedGpxSave> =
        withExportHike(hikeId) { gpxSaveSnapshots.prepare(it, requestId) }

    suspend fun writePreparedGpxSave(requestId: String, uriString: String): Result<Unit> =
        gpxSaveSnapshots.write(requestId, uriString)

    suspend fun discardPreparedGpxSave(requestId: String) = gpxSaveSnapshots.discard(requestId)

    suspend fun sweepExpiredGpxSaves() = gpxSaveSnapshots.sweepExpired()

    suspend fun deleteEmptyExportDocument(uriString: String) = photoFileIo.deleteUriIfEmpty(uriString)

    suspend fun prepareHikeArchiveFileName(
        hikeId: HikeId,
        allowedMissingPhotoIds: Set<String>
    ): Result<HikeArchiveSavePlan> = withExportHike(hikeId) { hike ->
        withContext(ioDispatcher) {
            runPhotoCatching {
                val filesById = collectArchiveFiles(hike)
                val stem = HikePhotoArchiveBuilder.archiveStem(hike)
                val limits = archiveLimits()
                val plan = withContext(defaultDispatcher) {
                    val hasPhoto = { photo: HikePhoto -> filesById.containsKey(photo.id) }
                    val fileName = HikePhotoArchiveBuilder.validate(
                        hike = hike,
                        stem = stem,
                        hasPhoto = hasPhoto,
                        photoByteCount = { filesById[it.id]?.length() },
                        limits = limits,
                        allowedMissingPhotoIds = allowedMissingPhotoIds
                    )
                    HikeArchiveSavePlan(
                        fileName = fileName,
                        photoIds = HikePhotoArchiveBuilder.inspect(hike, hasPhoto).includedPhotoIds
                    )
                }
                Result.success(plan)
            }
        }
    }

    suspend fun exportHikeArchiveToUri(
        hikeId: HikeId,
        uriString: String,
        allowedMissingPhotoIds: Set<String>,
        requiredPhotoIds: Set<String>
    ): Result<Unit> = withExportHike(hikeId, uriString) { hike ->
        writeArchive(hike, uriString, allowedMissingPhotoIds, requiredPhotoIds)
    }

    private suspend fun writeArchive(
        hike: Hike,
        uriString: String,
        allowedMissingPhotoIds: Set<String>,
        requiredPhotoIds: Set<String>
    ): Result<Unit> = withContext(ioDispatcher) {
        // The whole ZIP is staged before the destination is opened, so an original that goes
        // missing mid-write refuses the export without truncating a file the hiker chose to
        // replace. Once copying starts, writeStreamToUri deletes a partial file itself. Refused
        // before that, only the picker's still-empty document goes.
        var writeStarted = false
        try {
            runPhotoCatching {
                archiveStagingLock.withLock {
                    val staged = stagedArchivePath()
                    try {
                        val bundle = prepareArchiveExport(hike, allowedMissingPhotoIds, requiredPhotoIds)
                        staged.outputStream().buffered().use(bundle::writeTo)
                        writeStarted = true
                        photoFileIo.writeStreamToUri(uriString) { output ->
                            staged.inputStream().use { it.copyTo(output) }
                        }
                    } finally {
                        staged.delete()
                    }
                }
            }
        } finally {
            if (!writeStarted) {
                withContext(NonCancellable) { photoFileIo.deleteUriIfEmpty(uriString) }
            }
        }
    }

    /** Writes the hike as [format] into the share cache for Android's share sheet. */
    suspend fun prepareShareFile(
        hikeId: HikeId,
        format: HikeExportFormat,
        allowedMissingPhotoIds: Set<String>
    ): Result<PreparedShareFile> = withExportHike(hikeId) { hike ->
        when (format) {
            HikeExportFormat.GPX -> preparePlainGpxShare(hike)

            HikeExportFormat.PHOTO_ARCHIVE -> withContext(ioDispatcher) {
                runPhotoCatching {
                    val bundle = prepareArchiveExport(hike, allowedMissingPhotoIds)
                    shareFiles.write(bundle.prepared.fileName, format.mimeType, writeContent = bundle::writeTo)
                }
            }
        }
    }

    private suspend fun preparePlainGpxShare(hike: Hike): Result<PreparedShareFile> {
        val context = currentCoroutineContext()
        var exceedsImportLimits = false
        return shareFiles.write(GpxExporter.fileName(hike), HikeExportFormat.GPX.mimeType) { output ->
            exceedsImportLimits = GpxExporter.writePlainGpx(hike, output, context::ensureActive).exceedsImportLimits()
        }.map { it.copy(exceedsGpxImportLimits = exceedsImportLimits) }
    }

    suspend fun discardPreparedHikeShare(prepared: PreparedShareFile) = shareFiles.discard(prepared)

    /** Writes the kept recording's GPX into the share cache under its file name. */
    suspend fun prepareGpxShareFile(exported: ExportedGpx): Result<PreparedShareFile> =
        shareFiles.write(exported.fileName, HikeExportFormat.GPX.mimeType) { output ->
            output.write(exported.xml.toByteArray(Charsets.UTF_8))
        }

    private suspend fun prepareArchiveExport(
        hike: Hike,
        allowedMissingPhotoIds: Set<String>,
        requiredPhotoIds: Set<String> = emptySet()
    ): PreparedArchiveExport {
        val filesById = collectArchiveFiles(hike)
        val stem = HikePhotoArchiveBuilder.archiveStem(hike)
        val limits = archiveLimits()
        val prepared = withContext(defaultDispatcher) {
            HikePhotoArchiveBuilder.prepareArchive(
                hike = hike,
                stem = stem,
                hasPhoto = { filesById.containsKey(it.id) },
                photoByteCount = { filesById[it.id]?.length() },
                limits = limits,
                allowedMissingPhotoIds = allowedMissingPhotoIds,
                requiredPhotoIds = requiredPhotoIds
            )
        }
        return PreparedArchiveExport(prepared = prepared, filesById = filesById)
    }

    /** The path for one Save's ZIP, in a folder that is there: Android may clear the cache at any time. */
    private suspend fun stagedArchivePath(): File {
        val staged = stagingManager.newArchiveSavePath()
        val stagingDir = checkNotNull(staged.parentFile)
        if (!stagingDir.isDirectory && !stagingDir.mkdirs()) {
            throw IOException("Unable to create the archive staging folder")
        }
        return staged
    }

    private class PreparedArchiveExport(val prepared: PreparedHikeArchive, private val filesById: Map<String, File>) {
        fun writeTo(output: OutputStream) {
            prepared.writeTo(output) { photo ->
                // A file deleted since it was found reads as missing, which the writer refuses.
                filesById[photo.id]?.let { file ->
                    try {
                        file.inputStream()
                    } catch (_: FileNotFoundException) {
                        null
                    }
                }
            }
        }
    }

    private suspend fun collectArchiveFiles(hike: Hike): Map<String, File> {
        val ordered = hike.orderedPhotos
        val filesById = LinkedHashMap<String, File>(ordered.size)
        for (photo in ordered) {
            if (!photo.recordsPlaceOnly) {
                photoStore.originalFile(photo)?.let { filesById[photo.id] = it }
            }
        }
        return filesById
    }

    /** Read one version of the hike, then validate the exact line going into the file outside Room. */
    private suspend fun <T> withExportHike(
        hikeId: HikeId,
        destination: String? = null,
        block: suspend (Hike) -> Result<T>
    ): Result<T> {
        val hike = readExportHike(hikeId.value).getOrElse { failure ->
            if (destination != null) deleteEmptyExportDocument(destination)
            return Result.failure(failure)
        }
        return block(hike)
    }

    private suspend fun readExportHike(id: String): Result<Hike> = withContext(defaultDispatcher) {
        try {
            val rows = database.withTransaction {
                val hike = hikeDao.getHikeById(id) ?: return@withTransaction null
                ExportRows(
                    hike = hike,
                    chunks = hikeDao.getRouteChunks(id),
                    places = trailPointDao.getByHikeId(id),
                    photos = hikePhotoDao.getByHikeId(id)
                )
            } ?: return@withContext Result.failure(NoSuchElementException("Hike not found: $id"))
            val route = decodeCurrentRouteForExport(rows.hike.routePointCount, rows.chunks)
                ?: return@withContext Result.failure(HikeExportReadException())
            Result.success(rows.hike.toDomainWithRoute(route, rows.places, rows.photos))
        } catch (failure: SQLException) {
            Result.failure(HikeExportReadException(failure))
        }
    }

    private class ExportRows(
        val hike: HikeEntity,
        val chunks: List<HikeRouteChunkEntity>,
        val places: List<TrailPointEntity>,
        val photos: List<HikePhotoEntity>
    )
}
