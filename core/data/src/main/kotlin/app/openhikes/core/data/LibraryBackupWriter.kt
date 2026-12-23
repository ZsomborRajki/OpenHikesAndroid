package app.openhikes.core.data

import android.annotation.SuppressLint
import android.database.SQLException
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Writes the whole library into the document the hiker picked, on record in [journal] all the while.
 *
 * Opening a document for writing empties it, and access to one picked document allows neither a
 * second file beside it nor a swap. So when the hiker picks a file that already holds something, the
 * new backup is built whole in [stagedBackup] first, and theirs is opened only to copy it in: a
 * library that cannot be read, or an app that ends meanwhile, leaves it as it was. A phone without
 * room for that second copy writes straight into the document.
 */
internal class LibraryBackupWriter(
    private val exporter: LibraryArchiveExporter,
    private val fileIo: LibraryArchiveFileIo,
    private val journal: LibraryTransferJournal,
    private val stagedBackup: File,
    private val clock: OpenHikesClock,
    private val ioDispatcher: CoroutineDispatcher
) {
    /** Free space for [stagedBackup]; tests lower it. */
    internal var freeBytes: () -> Long = ::usableBytes

    /**
     * Writes the backup to [uriString]. A library that cannot fit within the bounds a restore
     * enforces is refused before the document is opened, so only the picker's still-empty file goes
     * and a backup the hiker chose to replace is kept; a backup that fails once the document is open
     * is deleted, as far as its provider allows, rather than left truncated.
     */
    suspend fun write(uriString: String, onProgress: (completed: Int, total: Int?) -> Unit): LibraryBackupOutcome {
        var opened = false
        var outcome: LibraryBackupOutcome? = null
        val onOpened: suspend () -> Unit = {
            opened = true
            journal.documentOpened()
        }
        try {
            val document = fileIo.describe(uriString)
            journal.beginBackup(uriString, document, startedAtEpochMillis = clock.nowEpochMillis())
            outcome = withContext(ioDispatcher) {
                val measured = exporter.preflight()
                when {
                    measured.refusal != null -> measured.refusal
                    document.holdsContents && hasRoomFor(measured.byteCount) ->
                        replace(uriString, onProgress, onOpened)
                    else -> fileIo.write(uriString) { output ->
                        onOpened()
                        exporter.export(output, onProgress)
                    }
                }
            }
        } catch (_: IOException) {
            // Reported below as a failed write.
        } catch (_: SQLException) {
            // Reported below as a failed write.
        } catch (_: SecurityException) {
            // The provider withdrew access to the picked document.
        } finally {
            withContext(NonCancellable) {
                if (outcome !is LibraryBackupOutcome.BackedUp) {
                    if (opened) fileIo.delete(uriString) else fileIo.deleteIfEmpty(uriString)
                }
                journal.end()
            }
        }
        return outcome ?: LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.WRITE_FAILED)
    }

    private suspend fun replace(
        uriString: String,
        onProgress: (completed: Int, total: Int?) -> Unit,
        onOpened: suspend () -> Unit
    ): LibraryBackupOutcome = try {
        val outcome = stagedBackup.outputStream().buffered().use { exporter.export(it, onProgress) }
        if (outcome is LibraryBackupOutcome.BackedUp) {
            onProgress(0, null)
            fileIo.write(uriString) { output ->
                onOpened()
                stagedBackup.inputStream().use { it.copyTo(output) }
            }
        }
        outcome
    } finally {
        stagedBackup.delete()
    }

    /** The staged copy is deleted again, so there is no need to ask the system to clear other apps' caches. */
    @SuppressLint("UsableSpace")
    private fun usableBytes(): Long = stagedBackup.parentFile?.usableSpace ?: 0L

    private fun hasRoomFor(byteCount: Long): Boolean =
        freeBytes() - byteCount >= LibraryRestoreStaging.FREE_SPACE_RESERVE_BYTES
}
