package app.openhikes.core.data

import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.photos.HikeArchiveContents
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.common.photos.HikeArchiveReader
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportLimits
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxPhotoWaypoint
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.HikePhotoLicense
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Main-safe restore of a single-hike `<stem>.zip` archive (written by `HikePhotoArchiveBuilder`, on
 * Android or iOS) into the library: the route and places through the same path a `.gpx` takes, and
 * the archive's photographs as real attachments rather than the place-only markers a lone `.gpx`
 * can offer.
 *
 * - [HikeArchiveReader] stages the archive under [stagingRoot] within its bounds, and the staging
 *   folder is deleted whatever the outcome.
 * - A photo waypoint whose `<link href>` finds a readable image becomes a photo with the waypoint's
 *   place, time, and credit; one whose file is missing stays a place-only marker. Any other image in
 *   `Photos/` is an unanchored photo (the `.gpx` cannot mention one), dated by its EXIF capture time,
 *   else by the hike's date.
 * - Originals are written to [HikePhotoStore] before the hike's rows commit and deleted again if the
 *   restore does not finish, so no row points at a missing file and no file outlives a failed restore.
 */
internal class HikeArchiveImportStore(
    private val stagingRoot: File,
    private val gpxImportStore: GpxImportStore,
    private val photoStore: HikePhotoStore,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher
) {
    /** Whether the document at [uriString] is a zip; `false` when it cannot be opened at all. */
    suspend fun isArchive(source: GpxFileSource, uriString: String): Boolean = withContext(ioDispatcher) {
        try {
            source.stream(uriString, HikeArchiveReader::startsLikeZip) == true
        } catch (_: IOException) {
            false
        }
    }

    suspend fun restore(source: GpxFileSource, uriString: String): GpxImportResult = withContext(ioDispatcher) {
        val stagingDir = File(stagingRoot, UUID.randomUUID().toString())
        try {
            if (!stagingDir.mkdirs()) throw IOException("Unable to stage the archive")
            when (val read = source.stream(uriString) { input -> HikeArchiveReader.read(input, stagingDir) }) {
                null -> GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
                is GpxParseResult.Failure -> GpxImportResult.Failure(read.reason)
                is GpxParseResult.Success -> restoreContents(read.value)
            }
        } catch (_: IOException) {
            GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private suspend fun restoreContents(contents: HikeArchiveContents): GpxImportResult =
        when (val parsed = gpxImportStore.parseTracks(contents.gpxBytes, ARCHIVE_GPX_LIMITS)) {
            is GpxParseResult.Failure -> GpxImportResult.Failure(parsed.reason)
            is GpxParseResult.Success -> if (parsed.value.size > 1) {
                GpxImportResult.Failure(GpxImportFailure.MULTIPLE_TRACKS)
            } else {
                persistWithPhotos(parsed.value.single(), contents)
            }
        }

    private suspend fun persistWithPhotos(track: GpxTrack, contents: HikeArchiveContents): GpxImportResult {
        val written = ArrayList<GpxImportStore.RestoredPhoto>()
        var committed = false
        try {
            val markers = ArrayList<GpxPhotoWaypoint>()
            val claimed = HashSet<File>()
            for (waypoint in track.photos) {
                val file = waypoint.archiveHref?.let(contents::photoFileFor)?.takeIf(claimed::add)
                val restored = file?.let { restorePhoto(it, waypoint) }
                if (restored != null) written.add(restored) else markers.add(waypoint)
            }
            for (file in contents.photoFiles.values) {
                if (file !in claimed) restorePhoto(file, waypoint = null)?.let(written::add)
            }
            // The rows own the files from the moment they commit, even if this call is cancelled after.
            return gpxImportStore.persistRestoredTrack(
                track = track.copy(photos = markers),
                fileName = contents.gpxFileName,
                photos = written,
                onCommitted = { committed = true }
            )
        } finally {
            if (!committed) {
                withContext(NonCancellable) { photoStore.deleteFiles(written.map { it.asStoredFile() }) }
            }
        }
    }

    /**
     * Copies one staged image into the photo store, or returns `null` when it is not an image this
     * app can show. A failed write throws, failing the whole restore rather than dropping a photo.
     */
    private suspend fun restorePhoto(file: File, waypoint: GpxPhotoWaypoint?): GpxImportStore.RestoredPhoto? {
        val bytes = file.readBytes()
        val extension = ImageDataFormat.detectExtension(bytes) ?: return null
        val id = UUID.randomUUID().toString()
        photoStore.writeOriginal(id, bytes, extension).getOrElse { throw IOException("Unable to store photo", it) }
        file.delete()
        val capturedAt = waypoint?.capturedAtEpochMillis
            ?: withContext(defaultDispatcher) { PhotoMetadataCodec.readMetadata(bytes).capturedAtEpochMillis }
        return GpxImportStore.RestoredPhoto(
            id = id,
            pathExtension = extension,
            capturedAtEpochMillis = capturedAt,
            coordinate = waypoint?.coordinate,
            importedAuthorName = waypoint?.authorName,
            license = waypoint?.license()
        )
    }

    private fun GpxPhotoWaypoint.license(): HikePhotoLicense? = licenseName?.let { name ->
        sourceUrl?.let { source -> HikePhotoLicense(name = name, sourceUrl = source) }
    }

    /** The photo store names an original and its thumbnail by id and extension alone. */
    private fun GpxImportStore.RestoredPhoto.asStoredFile() = HikePhoto(
        id = id,
        hikeId = HikeId(id),
        capturedAtEpochMillis = 0L,
        pathExtension = pathExtension
    )

    companion object {
        const val STAGING_DIR_NAME = "hike_archive_import"

        /**
         * An archive's `.gpx` links every photo it carries and lists every saved place, so its markers
         * share the archive's bounds, and an archive past them fails rather than restoring part of a hike.
         */
        private val ARCHIVE_GPX_LIMITS = GpxImportLimits(
            maxPlaces = HikeArchiveLimits.STANDARD_MAX_PLACES,
            maxPhotos = HikeArchiveLimits.STANDARD_MAX_PHOTOS,
            rejectExcessWaypoints = true
        )
    }
}
