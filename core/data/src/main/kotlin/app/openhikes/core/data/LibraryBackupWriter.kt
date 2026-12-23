package app.openhikes.core.data

import android.annotation.SuppressLint
import android.database.SQLException
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.backup.LibraryTransferRecord.Stage
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import java.io.File
import java.io.IOException
import java.io.OutputStream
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
 *
 * The backup's creation time also tells it from any other: the record keeps it, and the document
 * begins with it.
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
     * and a backup the hiker chose to replace is kept. What a backup that fails later leaves is
     * removed or named by the outcome, as [LibraryTransferJournal] decides.
     */
    suspend fun write(uriString: String, onProgress: (completed: Int, total: Int?) -> Unit): LibraryBackupOutcome {
        var outcome: LibraryBackupOutcome? = null
        var incompleteFile: String? = null
        try {
            outcome = withContext(ioDispatcher) { writeOnRecord(uriString, onProgress) }
        } catch (_: IOException) {
            // Reported below as a failed write.
        } catch (_: SQLException) {
            // Reported below as a failed write.
        } catch (_: SecurityException) {
            // The provider withdrew access to the picked document.
        } finally {
            withContext(NonCancellable) {
                incompleteFile = journal.end(backupFailed = outcome !is LibraryBackupOutcome.BackedUp)
            }
        }
        return when (val ended = outcome) {
            is LibraryBackupOutcome.Failed -> ended.copy(incompleteFile = incompleteFile)
            null -> LibraryBackupOutcome.Failed(
                LibraryBackupOperation.BACK_UP,
                LibraryBackupFailure.WRITE_FAILED,
                incompleteFile = incompleteFile
            )
            else -> ended
        }
    }

    private suspend fun writeOnRecord(
        uriString: String,
        onProgress: (completed: Int, total: Int?) -> Unit
    ): LibraryBackupOutcome {
        val createdAtEpochMillis = clock.nowEpochMillis()
        val replacesFile = journal.beginBackup(uriString, createdAtEpochMillis)
        val measured = exporter.preflight(createdAtEpochMillis)
        return when {
            measured.refusal != null -> measured.refusal
            replacesFile && hasRoomFor(measured.byteCount) -> replace(uriString, createdAtEpochMillis, onProgress)
            else -> writeDocument(uriString) { output ->
                exporter.export(output, createdAtEpochMillis, onProgress) { journal.reached(Stage.FINISHING) }
            }
        }
    }

    private suspend fun <T> writeDocument(uriString: String, block: suspend (OutputStream) -> T): T {
        journal.reached(Stage.OPENING)
        return fileIo.write(uriString) { output ->
            journal.reached(Stage.WRITING)
            block(output)
        }
    }

    private suspend fun replace(
        uriString: String,
        createdAtEpochMillis: Long,
        onProgress: (completed: Int, total: Int?) -> Unit
    ): LibraryBackupOutcome = try {
        val outcome = stagedBackup.outputStream().buffered().use { staged ->
            exporter.export(staged, createdAtEpochMillis, onProgress)
        }
        if (outcome is LibraryBackupOutcome.BackedUp) {
            onProgress(0, null)
            // Opened before the document is, and held: Android may clear the cache at any time.
            stagedBackup.inputStream().use { staged ->
                writeDocument(uriString) { output -> staged.copyTo(output) }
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
