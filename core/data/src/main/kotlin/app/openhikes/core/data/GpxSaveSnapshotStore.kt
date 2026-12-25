package app.openhikes.core.data

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.gpx.GpxExporter
import app.openhikes.core.model.Hike
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The GPX as it was when Save to Files opened. The private cache may be reclaimed at any time. */
internal class GpxSaveSnapshotStore(
    private val root: File,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher,
    private val documents: PhotoFileIo
) {
    suspend fun prepare(hike: Hike, requestId: String): Result<PreparedGpxSave> {
        val file = snapshot(requestId)
        var delivered = false
        return try {
            withContext(ioDispatcher) {
                val now = clock.nowEpochMillis()
                deleteExpired(now)
                val fileName = GpxExporter.fileName(hike)
                root.mkdirs()
                val context = currentCoroutineContext()
                val size = file.outputStream().buffered().use { output ->
                    GpxExporter.writePlainGpx(hike, output, context::ensureActive)
                }
                context.ensureActive()
                file.setLastModified(now)
                Result.success(PreparedGpxSave(fileName, size.exceedsImportLimits()))
            }.onSuccess { delivered = true }
        } catch (error: IOException) {
            Result.failure(error)
        } finally {
            // Cancellation can prevent delivery even after the whole file was prepared.
            if (!delivered) withContext(NonCancellable + ioDispatcher) { file.delete() }
        }
    }

    suspend fun write(requestId: String, uriString: String): Result<Unit> = withContext(ioDispatcher) {
        val file = snapshot(requestId)
        try {
            // Open the snapshot first. A cache miss must never truncate the destination.
            file.inputStream().use { input ->
                documents.writeStreamToUri(uriString) { output -> input.copyTo(output) }
            }
        } catch (_: FileNotFoundException) {
            documents.deleteUriIfEmpty(uriString)
            Result.failure(HikeExportSnapshotExpiredException())
        } finally {
            file.delete()
        }
    }

    suspend fun discard(requestId: String) {
        withContext(ioDispatcher) { snapshot(requestId).delete() }
    }

    /**
     * Deletes the snapshots past [RETENTION_MILLIS], for storage upkeep, so what an interrupted save
     * left does not wait for the next one. A younger snapshot stays, also an earlier process's: Android
     * can end the app while the hiker is still in the file picker, and the launch that brings them back
     * writes their file from it.
     */
    suspend fun sweepExpired() = withContext(ioDispatcher) { deleteExpired(clock.nowEpochMillis()) }

    private fun deleteExpired(now: Long) {
        root.listFiles()?.forEach { old ->
            if (now - old.lastModified() >= RETENTION_MILLIS) old.delete()
        }
    }

    private fun snapshot(requestId: String): File {
        val id = UUID.fromString(requestId)
        return File(root, "$id.gpx")
    }

    private companion object {
        const val RETENTION_MILLIS = 24 * 60 * 60 * 1_000L
    }
}
