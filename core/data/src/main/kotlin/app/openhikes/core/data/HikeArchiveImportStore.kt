package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.gpx.GpxParseResult
import app.openhikes.core.common.photos.ArchivedPhotoCredit
import app.openhikes.core.common.photos.HikeArchiveContents
import app.openhikes.core.common.photos.HikeArchiveCredits
import app.openhikes.core.common.photos.HikeArchiveLimits
import app.openhikes.core.common.photos.HikeArchiveReader
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.model.GpxImportFailure
import app.openhikes.core.model.GpxImportResult
import app.openhikes.core.model.GpxPhotoWaypoint
import app.openhikes.core.model.GpxTrack
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.LeftOutPhotos
import app.openhikes.core.model.PlausibleTimestamp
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
 * - [HikeArchiveReader] stages the archive in a folder of [stagingManager]'s within its bounds. The
 *   folder is deleted whatever the outcome, or at the next launch if the app was ended first.
 * - A photo waypoint whose `<link href>` finds a readable image becomes a photo with the waypoint's
 *   place, time, and credit; one whose file is missing stays a place-only marker. Any other image in
 *   `Photos/` is an unanchored photo (the `.gpx` cannot mention one). A photo the `.gpx` gives no usable
 *   time is dated by its EXIF capture time, held to the same rule ([PlausibleTimestamp]), else by the
 *   hike's date.
 * - A file Android cannot open as a picture, whatever it is called ([ImageDataFormat],
 *   [PhotoBitmapDecoder.canOpen]), is left out, counted and named in
 *   [GpxImportResult.Success.unopenedPhotos]; its waypoint stays a place-only marker. The files Windows
 *   leaves in folders of pictures are no photos of the hike, so they go without a word.
 * - A photo past [HikeArchiveLimits.maxPhotoBytes] never leaves the reader. It is counted and named in
 *   [GpxImportResult.Success.tooLargePhotos], and its waypoint stays a place-only marker too.
 * - A Wikimedia Commons copy keeps the credit the archive gives its file ([HikeArchiveCredits]),
 *   else the one its waypoint gives. A file the archive credits to somebody else but whose credit
 *   cannot be kept is left out rather than restored as the hiker's own picture, and counted in
 *   [GpxImportResult.Success.photosLeftOut] so the hiker is told.
 * - Originals are written to [HikePhotoStore] before the hike's rows commit and deleted again if the
 *   restore does not finish, so no row points at a missing file and no file outlives a failed restore.
 */
internal class HikeArchiveImportStore(
    private val stagingManager: PhotoStagingManager,
    private val gpxImportStore: GpxImportStore,
    private val photoStore: HikePhotoStore,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val archiveLimits: () -> HikeArchiveLimits = { HikeArchiveLimits() },
    private val canOpen: (ByteArray) -> Boolean = PhotoBitmapDecoder::canOpen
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
        val stagingDir = stagingManager.newArchiveDirectoryPath()
        try {
            if (!stagingDir.mkdirs()) return@withContext GpxImportResult.Failure(GpxImportFailure.NOT_SAVED)
            val limits = archiveLimits()
            when (val read = source.stream(uriString) { input -> HikeArchiveReader.read(input, stagingDir, limits) }) {
                null -> GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
                is GpxParseResult.Failure -> GpxImportResult.Failure(read.reason)
                is GpxParseResult.Success -> restoreContents(read.value, limits)
            }
        } catch (_: PhotoNotStoredException) {
            GpxImportResult.Failure(GpxImportFailure.NOT_SAVED)
        } catch (_: IOException) {
            GpxImportResult.Failure(GpxImportFailure.UNREADABLE)
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private suspend fun restoreContents(contents: HikeArchiveContents, limits: HikeArchiveLimits): GpxImportResult =
        when (val parsed = gpxImportStore.parseTracks(contents.gpxBytes, limits.toGpxImportLimits())) {
            is GpxParseResult.Failure -> GpxImportResult.Failure(parsed.reason)
            is GpxParseResult.Success -> if (parsed.value.size > 1) {
                GpxImportResult.Failure(GpxImportFailure.MULTIPLE_TRACKS)
            } else {
                photoStore.withArchiveWrites {
                    persistWithPhotos(parsed.value.single(), contents, contents.photoCredits(limits.maxPhotos))
                }
            }
        }

    private suspend fun persistWithPhotos(
        track: GpxTrack,
        contents: HikeArchiveContents,
        credits: Map<String, ArchivedPhotoCredit>
    ): GpxImportResult {
        val written = ArrayList<GpxImportStore.RestoredPhoto>()
        val originals = ArrayList<HikePhoto>()
        var committed = false
        try {
            val markers = ArrayList<GpxPhotoWaypoint>()
            val claimed = HashSet<String>()
            var leftOut = 0
            val unopened = ArrayList<String>()
            for (waypoint in track.photos) {
                val path = waypoint.archiveHref?.let(contents::photoPathFor)?.takeIf(claimed::add)
                val credit = path?.let { credits[it] ?: waypoint.credit() }
                if (credit == ArchivedPhotoCredit.Unusable) leftOut += 1
                val restored = path?.takeUnless { credit == ArchivedPhotoCredit.Unusable }?.let {
                    val credited = credit as? ArchivedPhotoCredit.Credited
                    restorePhoto(contents.photoFiles.getValue(it), waypoint, credited, originals::add)
                        .also { photo -> if (photo == null) unopened.add(it) }
                }
                if (restored != null) written.add(restored) else markers.add(waypoint)
            }
            for ((path, file) in contents.photoFiles) {
                val credit = credits[path]
                when {
                    path in claimed -> Unit
                    credit == ArchivedPhotoCredit.Unusable -> leftOut += 1
                    else -> restorePhoto(file, null, credit as? ArchivedPhotoCredit.Credited, originals::add)
                        ?.let(written::add)
                        ?: path.takeUnless(::isWindowsFolderFile)?.let(unopened::add)
                }
            }
            // The rows own the files from the moment they commit, even if this call is cancelled after.
            val result = gpxImportStore.persistRestoredTrack(
                track = track.copy(photos = markers),
                fileName = contents.gpxFileName,
                photos = written,
                onCommitted = { committed = true }
            )
            return result.leavingOut(leftOut, unopened, contents.tooLargePhotos.filterNot(::isWindowsFolderFile))
        } finally {
            if (!committed) {
                withContext(NonCancellable) { photoStore.deleteFiles(originals) }
            }
        }
    }

    /**
     * This result with the photos a kept hike lacks: how many for their credit, and the files that are
     * [unopened] and [tooLarge].
     */
    private fun GpxImportResult.leavingOut(
        photosLeftOut: Int,
        unopened: List<String>,
        tooLarge: List<String>
    ): GpxImportResult = if (this is GpxImportResult.Success) {
        copy(photosLeftOut = photosLeftOut, unopenedPhotos = named(unopened), tooLargePhotos = named(tooLarge))
    } else {
        this
    }

    private fun named(paths: List<String>): LeftOutPhotos =
        LeftOutPhotos(paths.size, paths.take(LeftOutPhotos.MAX_NAMES).map { it.substringAfterLast('/') })

    /**
     * Copies one staged image into the photo store, as a Wikimedia Commons copy under [credited] or
     * else as the hiker's own, or returns `null` when it is not an image this app can show. A failed
     * write throws, failing the whole restore rather than dropping a photo. [onStoring] is told of the
     * original before it is written, since a restore stopped during the write or after it returns nothing.
     */
    private suspend fun restorePhoto(
        file: File,
        waypoint: GpxPhotoWaypoint?,
        credited: ArchivedPhotoCredit.Credited?,
        onStoring: (HikePhoto) -> Unit
    ): GpxImportStore.RestoredPhoto? {
        val bytes = file.readBytes()
        val extension = ImageDataFormat.detectExtension(bytes)
            ?.takeIf { withContext(defaultDispatcher) { canOpen(bytes) } }
            ?: return null
        val id = UUID.randomUUID().toString()
        onStoring(storedFile(id, extension))
        photoStore.writeOriginal(id, bytes, extension).getOrElse { throw PhotoNotStoredException(it) }
        file.delete()
        val capturedAt = waypoint?.capturedAtEpochMillis ?: PlausibleTimestamp.validated(
            withContext(defaultDispatcher) { PhotoMetadataCodec.readMetadata(bytes).capturedAtEpochMillis },
            clock.nowEpochMillis()
        )
        return GpxImportStore.RestoredPhoto(
            id = id,
            pathExtension = extension,
            capturedAtEpochMillis = capturedAt,
            coordinate = waypoint?.coordinate,
            importedAuthorName = if (credited != null) credited.author else waypoint?.authorName,
            license = credited?.license
        )
    }

    private fun isWindowsFolderFile(path: String): Boolean =
        path.substringAfterLast('/').lowercase() in WINDOWS_FOLDER_FILES

    /** The credit a waypoint's `<desc>` and Commons `<link>` give, or `null` when it names no license. */
    private fun GpxPhotoWaypoint.credit(): ArchivedPhotoCredit? = licenseName?.let { name ->
        HikeArchiveCredits.credit(author = authorName, licenseName = name, licenseUrl = null, sourceUrl = sourceUrl)
    }

    /** The photo store names an original and its thumbnail by id and extension alone. */
    private fun storedFile(id: String, pathExtension: String) = HikePhoto(
        id = id,
        hikeId = HikeId(id),
        capturedAtEpochMillis = 0L,
        pathExtension = pathExtension
    )

    /** The archive was read, but the device would not keep one of its photos (a full disk). */
    private class PhotoNotStoredException(cause: Throwable) : IOException("Unable to store photo", cause)

    private companion object {
        val WINDOWS_FOLDER_FILES = setOf("thumbs.db", "desktop.ini")
    }
}
