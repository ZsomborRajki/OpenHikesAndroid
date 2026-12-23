package app.openhikes.core.data

import androidx.room.withTransaction
import app.openhikes.core.common.backup.ArchivedHike
import app.openhikes.core.common.backup.LibraryArchiveHikeWriteResult
import app.openhikes.core.common.backup.LibraryArchiveLayout
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.LibraryArchiveManifest
import app.openhikes.core.common.backup.LibraryArchiveWriteResult
import app.openhikes.core.common.backup.LibraryArchiveWriter
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.database.entity.HikeEntity
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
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
 * Writes every finished hike in the portable library into one backup within [limits], a hike at
 * a time: its rows are read in one transaction, mapped off the I/O thread, and streamed out with
 * its photo originals before the next hike is read. Recording drafts are not finished hikes and
 * stay out. Every completed backup passes the bounds a restore enforces; [preflight] checks them
 * before the destination is opened, so a library that cannot fit never costs the hiker a file.
 */
@Suppress("LongParameterList")
internal class LibraryArchiveExporter(
    private val database: OpenHikesDatabase,
    private val hikeDao: HikeDao,
    private val trailPointDao: TrailPointDao,
    private val hikeWalkDao: HikeWalkDao,
    private val hikePhotoDao: HikePhotoDao,
    private val photoStore: HikePhotoStore,
    private val defaultDispatcher: CoroutineDispatcher,
    private val limits: () -> LibraryArchiveLimits = { LibraryArchiveLimits() }
) {
    /** The size of the backup to be written, or the [refusal] when it cannot fit within [limits]. */
    class Measured(val byteCount: Long, val refusal: LibraryBackupOutcome.Failed?)

    /**
     * Whether the library can be backed up within [limits], and how large that backup is: the same
     * accounting [export] does, sizing originals from disk instead of reading them, writing nothing.
     */
    suspend fun preflight(createdAtEpochMillis: Long): Measured {
        val activeLimits = limits()
        val hikeIds = hikeDao.getAllFinishedHikes().map { it.id }
        val writer = LibraryArchiveWriter.measuring(activeLimits)
        var failure = writer.writeManifest(manifest(createdAtEpochMillis, hikeIds.size))?.let(::failed)
        for (hikeId in hikeIds) {
            if (failure != null) break
            currentCoroutineContext().ensureActive()
            val snapshot = readSnapshot(hikeId)
            if (snapshot != null) {
                failure = when (val prepared = prepareHike(snapshot, activeLimits.maxPhotoBytes)) {
                    is PreparedHikeResult.Failure -> prepared.outcome
                    is PreparedHikeResult.Ready -> {
                        val result = writer.measureHike(prepared.hike.archived) { photo ->
                            photo.file?.let(prepared.hike.originals::get)?.length()
                        }
                        (result as? LibraryArchiveHikeWriteResult.Failure)?.reason?.let(::failed)
                    }
                }
            }
        }
        failure = failure ?: (writer.writeCompletion() as? LibraryArchiveWriteResult.Failure)?.reason?.let(::failed)
        return Measured(byteCount = writer.totalBytes, refusal = failure)
    }

    /**
     * Streams the library into [output], which must be called on an I/O thread, and closes it. The
     * backup begins with [createdAtEpochMillis], and [onEnding] runs once all but its end is written.
     */
    suspend fun export(
        output: OutputStream,
        createdAtEpochMillis: Long,
        onProgress: (completed: Int, total: Int) -> Unit,
        onEnding: suspend () -> Unit = {}
    ): LibraryBackupOutcome {
        val activeLimits = limits()
        val hikeIds = hikeDao.getAllFinishedHikes().map { it.id }
        onProgress(0, hikeIds.size)
        return LibraryArchiveWriter(output, activeLimits).use { writer ->
            val failure = writer.writeManifest(manifest(createdAtEpochMillis, hikeIds.size))
            failure?.let(::failed) ?: exportToWriter(writer, hikeIds, activeLimits, onProgress, onEnding)
        }
    }

    private suspend fun exportToWriter(
        writer: LibraryArchiveWriter,
        hikeIds: List<String>,
        activeLimits: LibraryArchiveLimits,
        onProgress: (completed: Int, total: Int) -> Unit,
        onEnding: suspend () -> Unit
    ): LibraryBackupOutcome {
        var failure: LibraryBackupOutcome.Failed? = null
        val totals = ExportTotals()
        for ((index, hikeId) in hikeIds.withIndex()) {
            if (failure != null) break
            currentCoroutineContext().ensureActive()
            val snapshot = readSnapshot(hikeId)
            if (snapshot != null) {
                when (val prepared = prepareHike(snapshot, activeLimits.maxPhotoBytes)) {
                    is PreparedHikeResult.Failure -> failure = prepared.outcome
                    is PreparedHikeResult.Ready -> {
                        val result = writer.writeHike(prepared.hike.archived) { photo ->
                            photo.file?.let(prepared.hike.originals::get)?.let(::openStreamOrNull)
                        }
                        when (result) {
                            is LibraryArchiveHikeWriteResult.Written -> totals.add(prepared.hike, result)
                            is LibraryArchiveHikeWriteResult.Failure -> failure = failed(result.reason)
                        }
                    }
                }
            }
            if (failure == null) onProgress(index + 1, hikeIds.size)
        }
        failure?.let { return it }
        onEnding()
        return when (val completion = writer.writeCompletion()) {
            is LibraryArchiveWriteResult.Failure -> failed(completion.reason)
            // The completion record also counts truncated entries; the hiker hears about whole originals.
            is LibraryArchiveWriteResult.Completed -> LibraryBackupOutcome.BackedUp(
                hikeCount = totals.hikeCount,
                photoCount = totals.photoCount,
                oversizedPhotoCount = totals.oversizedPhotoCount,
                unavailablePhotoCount = totals.unavailablePhotoCount
            )
        }
    }

    private fun failed(reason: LibraryBackupFailure, hikeTitle: String? = null) =
        LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, reason, hikeTitle)

    private fun manifest(createdAtEpochMillis: Long, hikeCount: Int) =
        LibraryArchiveManifest(createdAtEpochMillis = createdAtEpochMillis, hikeCount = hikeCount)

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

    /**
     * [archived] names an original for every photo whose file is on disk within [maxPhotoBytes];
     * one past that size is left out by itself as oversized, so a restore can still stage the rest.
     */
    private class PreparedHike(
        val archived: ArchivedHike,
        val originals: Map<String, File>,
        val oversizedPhotoCount: Int,
        val unavailablePhotoCount: Int
    )

    private sealed interface PreparedHikeResult {
        class Ready(val hike: PreparedHike) : PreparedHikeResult

        class Failure(val outcome: LibraryBackupOutcome.Failed) : PreparedHikeResult
    }

    private suspend fun prepareHike(snapshot: LibraryHikeSnapshot, maxPhotoBytes: Long): PreparedHikeResult {
        val originals = LinkedHashMap<String, File>()
        val paths = HashMap<String, String>()
        var oversized = 0
        var unavailable = 0
        for (entity in snapshot.photos) {
            val photo = entity.toDomain()
            if (photo.recordsPlaceOnly) continue
            val file = photoStore.originalFile(photo)
            when {
                file == null -> unavailable += 1
                file.length() > maxPhotoBytes -> oversized += 1
                else -> {
                    val path = LibraryArchiveLayout.photoFile(originals.size + 1, photo.pathExtension)
                    originals[path] = file
                    paths[photo.id] = path
                }
            }
        }
        val archived = withContext(defaultDispatcher) { snapshot.toArchivedHikeOrNull(paths) }
            ?: return PreparedHikeResult.Failure(
                failed(LibraryBackupFailure.UNREADABLE_ROUTE, hikeTitle = snapshot.hike.displayTitle())
            )
        return PreparedHikeResult.Ready(PreparedHike(archived, originals, oversized, unavailable))
    }

    private class ExportTotals {
        var hikeCount = 0
        var photoCount = 0
        var oversizedPhotoCount = 0
        var unavailablePhotoCount = 0

        fun add(prepared: PreparedHike, written: LibraryArchiveHikeWriteResult.Written) {
            hikeCount += 1
            photoCount += written.photoCount
            oversizedPhotoCount += prepared.oversizedPhotoCount
            unavailablePhotoCount += prepared.unavailablePhotoCount + written.omittedPhotoCount
        }
    }

    private fun openStreamOrNull(file: File): InputStream? = try {
        file.inputStream()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

/** The name the hiker sees on the hike, as [app.openhikes.core.model.HikeSummary.displayTitle]. */
private fun HikeEntity.displayTitle(): String = customName?.takeIf { it.isNotEmpty() } ?: title
