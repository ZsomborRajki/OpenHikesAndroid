package app.openhikes.core.data

import android.annotation.SuppressLint
import android.database.SQLException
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
 * room for both copies writes straight into the document.
 */
internal class LibraryBackupWriter(
    private val exporter: LibraryArchiveExporter,
    private val fileIo: LibraryArchiveFileIo,
    private val journal: LibraryTransferJournal,
    private val stagedBackup: File,
    private val ioDispatcher: CoroutineDispatcher
) {
    /** Free space for [stagedBackup]; tests lower it. */
    internal var freeBytes: () -> Long = ::usableBytes

    /**
     * Writes the backup to [uriString]. A library that cannot fit within the bounds a restore
     * enforces is refused before the document is opened, so only the picker's still-empty file goes
     * and a backup the hiker chose to replace is kept. What a backup that fails later leaves is
     * named by the outcome, as [LibraryTransferJournal] decides.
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
        val mayReplaceFile = journal.beginBackup(uriString)
        val measured = exporter.preflight()
        return when {
            measured.refusal != null -> measured.refusal
            mayReplaceFile && hasRoomForTwo(measured.byteCount) -> replace(uriString, onProgress)
            else -> writeDocument(uriString) { output -> exporter.export(output, onProgress) }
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
        onProgress: (completed: Int, total: Int?) -> Unit
    ): LibraryBackupOutcome = try {
        val outcome = stagedBackup.outputStream().buffered().use { exporter.export(it, onProgress) }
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

    /**
     * Whether a backup of [byteCount] bytes fits twice. The document may be on this phone too, and
     * running out of room while the staged copy is written over it would cost the older file that a
     * backup written straight into it need not have.
     */
    private fun hasRoomForTwo(byteCount: Long): Boolean =
        freeBytes() - 2 * byteCount >= LibraryRestoreStaging.FREE_SPACE_RESERVE_BYTES
}
