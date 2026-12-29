package app.openhikes.core.data

import app.openhikes.core.common.HikeTitleWords
import app.openhikes.core.common.backup.ArchivedChildKind
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.ArchivedPhoto
import app.openhikes.core.common.backup.LibraryArchiveChildIds
import app.openhikes.core.common.backup.LibraryArchiveCodec
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.LibraryArchiveSanitizer
import app.openhikes.core.common.backup.StagedArchiveHike
import app.openhikes.core.common.photos.ImageDataFormat
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.LibraryBackupOutcome
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Merges staged backup hikes into the library by hike id, one hike per transaction.
 *
 * - A hike whose id is already in the library is left exactly as it is on this phone, so a restore
 *   never duplicates a hike or overwrites anything; running it again adds nothing new.
 * - A record that fails [LibraryArchiveSanitizer] is skipped and counted, never half-restored.
 * - Place, walk, and photo ids another hike already owns get fresh ids, because they are global
 *   row keys and Room's replace-on-conflict inserts would otherwise move another hike's rows.
 * - Photo originals are written to [HikePhotoStore] before the hike's rows commit and deleted again
 *   if the hike does not commit, so no row points at a missing file the restore meant to write.
 */
@Suppress("LongParameterList")
internal class LibraryArchiveImporter(
    private val database: OpenHikesDatabase,
    private val recovering: Boolean,
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikeWalkDao: HikeWalkDao,
    private val hikePhotoDao: HikePhotoDao,
    private val localStateRepairer: HikeLocalStateRepairer,
    private val photoStore: HikePhotoStore,
    private val defaultDispatcher: CoroutineDispatcher,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val routeCommits: TrailRouteCommits = TrailRouteCommits()
) {
    private sealed interface HikeOutcome {
        data class Restored(val missingPhotoCount: Int, val invalidPhotoCount: Int) : HikeOutcome
        data object AlreadyPresent : HikeOutcome
        data object Unreadable : HikeOutcome
    }

    private class PhotoWriteSummary(val missingPhotoCount: Int, val invalidPhotoCount: Int)

    /**
     * Must be called on an I/O thread. Throws [IOException] or a database error if a hike can't be
     * saved. A record without a title is named with [titleWords], in the language of the restore.
     */
    suspend fun restore(
        staged: List<StagedArchiveHike>,
        limits: LibraryArchiveLimits,
        titleWords: HikeTitleWords,
        onProgress: (completed: Int, total: Int) -> Unit
    ): LibraryBackupOutcome.Restored {
        val records = staged.filter { it.recordFile != null }
        var restoredHikeCount = 0
        var alreadyPresentCount = 0
        var unreadableCount = 0
        var missingPhotoCount = 0
        var invalidPhotoCount = 0
        onProgress(0, records.size)
        for ((index, hike) in records.withIndex()) {
            currentCoroutineContext().ensureActive()
            when (val outcome = restoreHike(hike, limits, titleWords)) {
                is HikeOutcome.Restored -> {
                    restoredHikeCount += 1
                    missingPhotoCount += outcome.missingPhotoCount
                    invalidPhotoCount += outcome.invalidPhotoCount
                }
                HikeOutcome.AlreadyPresent -> alreadyPresentCount += 1
                HikeOutcome.Unreadable -> unreadableCount += 1
            }
            onProgress(index + 1, records.size)
        }
        return LibraryBackupOutcome.Restored(
            restoredHikeCount = restoredHikeCount,
            alreadyPresentCount = alreadyPresentCount,
            unreadableCount = unreadableCount,
            missingPhotoCount = missingPhotoCount,
            invalidPhotoCount = invalidPhotoCount
        )
    }

    private suspend fun restoreHike(
        staged: StagedArchiveHike,
        limits: LibraryArchiveLimits,
        titleWords: HikeTitleWords
    ): HikeOutcome {
        val record = staged.recordFile?.inputStream()?.buffered()?.use(LibraryArchiveCodec::decodeHike)
        val sanitized = record?.let {
            withContext(defaultDispatcher) { LibraryArchiveSanitizer.sanitize(it, limits, titleWords) }
        }
        return when {
            sanitized == null -> HikeOutcome.Unreadable
            hikeDao.getHikeById(sanitized.id) != null -> HikeOutcome.AlreadyPresent
            else -> photoStore.withArchiveWrites { commit(withFreshChildIds(sanitized), staged) }
        }
    }

    private suspend fun withFreshChildIds(hike: ArchivedHike): ArchivedHike {
        val taken = mapOf(
            ArchivedChildKind.PLACE to
                hike.places.map { it.id }.filterTo(HashSet()) { trailPointDao.getById(it) != null },
            ArchivedChildKind.WALK to hike.walks.map { it.id }.filterTo(HashSet()) { hikeWalkDao.getById(it) != null },
            ArchivedChildKind.PHOTO to
                hike.photos.map { it.id }.filterTo(HashSet()) { hikePhotoDao.getById(it) != null }
        )
        return LibraryArchiveChildIds.withUniqueChildIds(
            hike = hike,
            isTaken = { kind, id -> taken[kind]?.contains(id) == true },
            newId = newId
        )
    }

    private suspend fun commit(hike: ArchivedHike, staged: StagedArchiveHike): HikeOutcome {
        val written = LinkedHashMap<String, String>()
        var committed = false
        val photoSummary: PhotoWriteSummary
        try {
            photoSummary = writePhotoOriginals(hike, staged, written)
            val rows = withContext(defaultDispatcher) { hike.toRestoredRows(written) }
            committed = routeCommits.insertRoute(database, HikeId(hike.id), rows.route) {
                if (hikeDao.getHikeById(hike.id) != null) {
                    false
                } else {
                    insert(rows)
                    database.hikeRevisionDao().markArchiveImport(hike.id, recovering)
                    true
                }
            }
            if (committed) localStateRepairer.upsertBestEffort(rows.localState)
        } finally {
            if (!committed) {
                withContext(NonCancellable) {
                    photoStore.deleteFiles(written.map { (id, extension) -> storedFile(id, extension) })
                }
            }
        }
        return if (committed) {
            HikeOutcome.Restored(photoSummary.missingPhotoCount, photoSummary.invalidPhotoCount)
        } else {
            HikeOutcome.AlreadyPresent
        }
    }

    private enum class PhotoRestoreResult { WRITTEN, SKIPPED_MARKER, MISSING, INVALID }

    /**
     * Stores a recognized original only if Android accepts its header, without decoding pixels.
     * Missing and invalid originals keep their metadata without a file and are counted separately
     * from place-only markers.
     */
    private suspend fun writePhotoOriginals(
        hike: ArchivedHike,
        staged: StagedArchiveHike,
        written: MutableMap<String, String>
    ): PhotoWriteSummary {
        var missing = 0
        var invalid = 0
        val stagedToDelete = HashSet<File>()
        try {
            for (photo in hike.photos) {
                when (restorePhotoOriginal(photo, staged, stagedToDelete, written)) {
                    PhotoRestoreResult.MISSING -> missing += 1
                    PhotoRestoreResult.INVALID -> invalid += 1
                    PhotoRestoreResult.WRITTEN,
                    PhotoRestoreResult.SKIPPED_MARKER -> Unit
                }
            }
        } finally {
            for (file in stagedToDelete) {
                file.delete()
            }
        }
        return PhotoWriteSummary(missingPhotoCount = missing, invalidPhotoCount = invalid)
    }

    private suspend fun restorePhotoOriginal(
        photo: ArchivedPhoto,
        staged: StagedArchiveHike,
        stagedToDelete: MutableSet<File>,
        written: MutableMap<String, String>
    ): PhotoRestoreResult = if (photo.isPlaceOnly) {
        PhotoRestoreResult.SKIPPED_MARKER
    } else {
        val file = staged.photoFileFor(photo.file)
        if (file == null) {
            PhotoRestoreResult.MISSING
        } else {
            stagedToDelete.add(file)
            val bytes = readBytesOrNull(file)
            val extension = bytes?.let(ImageDataFormat::detectExtension)
                ?.takeIf { withContext(defaultDispatcher) { PhotoBitmapDecoder.canOpen(bytes) } }
            if (bytes != null && extension != null) {
                photoStore.writeOriginal(photo.id, bytes, extension)
                    .getOrElse { throw IOException("Unable to store a restored photo", it) }
                written[photo.id] = extension
                PhotoRestoreResult.WRITTEN
            } else {
                PhotoRestoreResult.INVALID
            }
        }
    }

    private fun readBytesOrNull(file: File): ByteArray? = try {
        if (file.isFile) file.readBytes() else null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private suspend fun insert(rows: RestoredHikeRows) {
        hikeDao.insertHikeWithRoute(rows.hike, rows.routeChunks)
        if (rows.originalRouteChunks.isNotEmpty()) hikeDao.insertOriginalRouteChunks(rows.originalRouteChunks)
        if (rows.rawRouteChunks.isNotEmpty()) hikeDao.insertRawRouteChunks(rows.rawRouteChunks)
        if (rows.places.isNotEmpty()) trailPointDao.insertAll(rows.places)
        for (walk in rows.walks) hikeWalkDao.insert(walk)
        if (rows.photos.isNotEmpty()) hikePhotoDao.insertAll(rows.photos)
        // The retry link for Community photos the hike is still owed comes back with it.
        if (rows.pendingCommunityPhotos.isNotEmpty()) {
            hikePhotoDao.insertPendingCommonsPhotos(
                rows.pendingCommunityPhotos
            )
        }
    }

    /** The photo store names an original and its thumbnail by id and extension alone. */
    private fun storedFile(id: String, extension: String) = HikePhoto(
        id = id,
        hikeId = HikeId(id),
        capturedAtEpochMillis = 0L,
        pathExtension = extension
    )
}
