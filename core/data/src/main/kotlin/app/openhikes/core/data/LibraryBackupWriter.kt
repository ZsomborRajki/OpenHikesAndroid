package app.openhikes.core.data

import android.annotation.SuppressLint
import android.database.SQLException
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Opens the picked document and hands it to the block, which says how the backup went. */
private typealias DocumentWriter = suspend (suspend (OutputStream) -> LibraryBackupOutcome) -> LibraryBackupOutcome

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
     * and a backup the hiker chose to replace is kept; a backup that fails once writing has started,
     * up to its last byte being stored, is deleted unless another write might own it. A document
     * still held open or one that failed verification may contain a whole backup.
     */
    suspend fun write(uriString: String, onProgress: (completed: Int, total: Int?) -> Unit): LibraryBackupOutcome {
        var opened = false
        var holdsSomething = false
        var mustKeepDocument = false
        var outcome: LibraryBackupOutcome? = null
        try {
            outcome = withContext(ioDispatcher) {
                val document = fileIo.describe(uriString)
                holdsSomething = document.holdsSomething == true
                writeOnRecord(document, onProgress) { block ->
                    fileIo.write(
                        uriString,
                        listedEmpty = document.holdsSomething == false,
                        onCleanupAllowed = { allowed -> mustKeepDocument = !allowed }
                    ) { output ->
                        opened = true
                        val written = block(output)
                        if (written !is LibraryBackupOutcome.BackedUp) {
                            // Deleted below: storing it first could take long, and fail in a way that hides why.
                            outcome = written
                            throw IOException("The library could not be written")
                        }
                        written
                    }
                }
            }
        } catch (_: DocumentStillOpenException) {
            // Reported below as a failed write.
            mustKeepDocument = true
        } catch (_: UnverifiedDocumentException) {
            // The URI may name another backup, even after this write opened it.
            mustKeepDocument = true
        } catch (_: IOException) {
            // Reported below as a failed write, unless the outcome says why already.
        } catch (_: SQLException) {
            // Reported below as a failed write.
        } finally {
            withContext(NonCancellable) {
                if (outcome !is LibraryBackupOutcome.BackedUp && !mustKeepDocument) {
                    when {
                        opened -> fileIo.delete(uriString)
                        // Nothing cancels this: a provider asked for more here could hold up the next backup.
                        !holdsSomething -> fileIo.deleteIfEmpty(uriString)
                    }
                }
                journal.strikeOff()
            }
        }
        return outcome ?: LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.WRITE_FAILED)
    }

    private suspend fun writeOnRecord(
        document: PickedArchiveDocument,
        onProgress: (completed: Int, total: Int?) -> Unit,
        writeDocument: DocumentWriter
    ): LibraryBackupOutcome {
        val file = InterruptedBackupFile(document.name, isUntouchedOlderFile = document.holdsSomething == true)
        journal.record(file)
        val measured = exporter.preflight()
        // The record changes before the document is opened and never after: a phone with no room left
        // for it must not make a backup fail, and be deleted, that would have been written whole.
        val openAndWrite: DocumentWriter = { block ->
            journal.record(file.copy(isUntouchedOlderFile = false))
            writeDocument(block)
        }
        return when {
            measured.refusal != null -> measured.refusal
            document.holdsSomething != false && hasRoomFor(2 * measured.byteCount) -> replace(onProgress, openAndWrite)
            else -> openAndWrite { output -> exporter.export(output, onProgress) }
        }
    }

    private suspend fun replace(
        onProgress: (completed: Int, total: Int?) -> Unit,
        writeDocument: DocumentWriter
    ): LibraryBackupOutcome = try {
        val built = stagedBackup.outputStream().buffered().use { exporter.export(it, onProgress) }
        if (built is LibraryBackupOutcome.BackedUp) {
            // Asked again: another app may have filled the phone while this was built.
            if (!hasRoomFor(stagedBackup.length())) throw IOException("No room left to copy the backup")
            onProgress(0, null)
            // Opened before the document is, and held: Android may clear the cache at any time.
            stagedBackup.inputStream().use { staged ->
                writeDocument { output ->
                    staged.copyTo(output)
                    built
                }
            }
        } else {
            built
        }
    } finally {
        stagedBackup.delete()
    }

    /** The staged copy is deleted again, so there is no need to ask the system to clear other apps' caches. */
    @SuppressLint("UsableSpace")
    private fun usableBytes(): Long = stagedBackup.parentFile?.usableSpace ?: 0L

    /**
     * Whether [byteCount] more bytes fit. The document may be on this phone too, and running out of
     * room while the staged copy is written over it would cost the older file that a backup written
     * straight into it need not have.
     */
    private fun hasRoomFor(byteCount: Long): Boolean =
        freeBytes() - byteCount >= LibraryRestoreStaging.FREE_SPACE_RESERVE_BYTES
}
