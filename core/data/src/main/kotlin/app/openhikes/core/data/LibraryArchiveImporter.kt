package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.common.backup.ArchivedChildKind
import app.openhikes.core.common.backup.ArchivedHike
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
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikeWalkDao: HikeWalkDao,
    private val hikePhotoDao: HikePhotoDao,
    private val localStateRepairer: HikeLocalStateRepairer,
    private val photoStore: HikePhotoStore,
    private val defaultDispatcher: CoroutineDispatcher,
    private val newId: () -> String = { UUID.randomUUID().toString() }
) {
    private enum class HikeOutcome { RESTORED, ALREADY_PRESENT, UNREADABLE }

    /** Must be called on an I/O thread. Throws [IOException] or a database error if a hike can't be saved. */
    suspend fun restore(
        staged: List<StagedArchiveHike>,
        limits: LibraryArchiveLimits,
        onProgress: (completed: Int, total: Int) -> Unit
    ): LibraryBackupOutcome.Restored {
        val records = staged.filter { it.recordFile != null }
        val counts = HashMap<HikeOutcome, Int>()
        onProgress(0, records.size)
        for ((index, hike) in records.withIndex()) {
            currentCoroutineContext().ensureActive()
            val outcome = restoreHike(hike, limits)
            counts[outcome] = (counts[outcome] ?: 0) + 1
            onProgress(index + 1, records.size)
        }
        return LibraryBackupOutcome.Restored(
            restoredHikeCount = counts[HikeOutcome.RESTORED] ?: 0,
            alreadyPresentCount = counts[HikeOutcome.ALREADY_PRESENT] ?: 0,
            unreadableCount = counts[HikeOutcome.UNREADABLE] ?: 0
        )
    }

    private suspend fun restoreHike(staged: StagedArchiveHike, limits: LibraryArchiveLimits): HikeOutcome {
        val record = staged.recordFile?.inputStream()?.buffered()?.use(LibraryArchiveCodec::decodeHike)
        val sanitized = record?.let { withContext(defaultDispatcher) { LibraryArchiveSanitizer.sanitize(it, limits) } }
        return when {
            sanitized == null -> HikeOutcome.UNREADABLE
            hikeDao.getHikeById(sanitized.id) != null -> HikeOutcome.ALREADY_PRESENT
            else -> commit(withFreshChildIds(sanitized), staged)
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
        try {
            writePhotoOriginals(hike, staged, written)
            val rows = withContext(defaultDispatcher) { hike.toRestoredRows(written) }
            committed = database.withTransaction {
                if (hikeDao.getHikeById(hike.id) != null) {
                    false
                } else {
                    insert(rows)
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
        return if (committed) HikeOutcome.RESTORED else HikeOutcome.ALREADY_PRESENT
    }

    /**
     * Copies each staged original that is a real image into the photo store under its photo's id,
     * recording the extension its bytes prove. A photo whose original is missing or not an image
     * keeps its record without a file, as it would on a phone where the file was lost.
     */
    private suspend fun writePhotoOriginals(
        hike: ArchivedHike,
        staged: StagedArchiveHike,
        written: MutableMap<String, String>
    ) {
        for (photo in hike.photos) {
            val file = staged.photoFileFor(photo.file) ?: continue
            val bytes = file.readBytes()
            ImageDataFormat.detectExtension(bytes)?.let { extension ->
                photoStore.writeOriginal(photo.id, bytes, extension)
                    .getOrElse { throw IOException("Unable to store a restored photo", it) }
                written[photo.id] = extension
                file.delete()
            }
        }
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
