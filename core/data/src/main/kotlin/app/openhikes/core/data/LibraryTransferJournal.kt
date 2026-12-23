package app.openhikes.core.data

import app.openhikes.core.common.backup.LibraryTransferRecord
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.LibraryBackupOutcome
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Tells the next launch of a library backup or restore the process did not live to finish. Android
 * can end the app, or the phone restart, without any code here running, so a transfer is written
 * down in [recordFile] before it touches anything and struck off once it has an outcome. A record
 * found at launch is a transfer that never got one.
 *
 * A backup's record also says whether its document had been opened, which empties it. Only a document
 * the backup had opened is deleted, and only while it is not a whole backup, so an older file the
 * hiker chose to replace stays if the backup had not reached it, and so does a backup that was done
 * just before the process ended. Access to the document is held for as long as the record needs it.
 *
 * What was found stays on record until the hiker dismisses it ([told]), so a launch that ends before
 * they see it does not lose it. A launch on temporary storage leaves the record and the document for
 * a later one: with the library out of reach, even a cut-off backup may be worth something.
 */
internal class LibraryTransferJournal(
    private val recordFile: File,
    private val stagedFiles: List<File>,
    private val fileIo: LibraryArchiveFileIo,
    private val libraryStorage: LibraryStorage,
    private val ioDispatcher: CoroutineDispatcher
) {
    private val mutex = Mutex()
    private var hasLooked = false
    private var untold: LibraryBackupOutcome.Interrupted? = null
    private var current: LibraryTransferRecord? = null

    /**
     * The transfer an earlier process left unfinished, until the hiker has been [told]. The first
     * call of a process cleans up after it; no transfer may [begin][beginBackup] before that.
     */
    suspend fun interruption(): LibraryBackupOutcome.Interrupted? = locked {
        if (!hasLooked) {
            hasLooked = true
            if (libraryStorage.isDurable()) untold = settle()
        }
        untold
    }

    /** Forgets the [interruption] the hiker has read. */
    suspend fun told() = locked {
        if (untold != null) {
            untold = null
            recordFile.delete()
        }
    }

    /** Throws [IOException] when the restore cannot be written down, and so must not start. */
    suspend fun beginRestore() = locked { begin(LibraryTransferRecord()) }

    /** Throws [IOException] when the backup cannot be written down, and so must not start. */
    suspend fun beginBackup(uriString: String, document: PickedArchiveDocument, startedAtEpochMillis: Long) = locked {
        begin(
            LibraryTransferRecord(
                LibraryTransferRecord.Backup(
                    uri = uriString,
                    name = document.name,
                    replacesFile = document.holdsContents,
                    startedAtEpochMillis = startedAtEpochMillis
                )
            )
        )
        fileIo.keepAccess(uriString)
    }

    /** The backup under way has opened its document, which holds nothing of the hiker's any more. */
    suspend fun documentOpened() = locked {
        val backup = checkNotNull(current?.backup) { "No backup is under way" }
        begin(LibraryTransferRecord(backup.copy(opened = true)))
    }

    /** The transfer under way has its outcome. */
    suspend fun end() = locked {
        // In this order: a finished backup still on record without access could not be told from a cut-off one.
        recordFile.delete()
        current?.backup?.let { fileIo.releaseAccess(it.uri) }
        current = null
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(ioDispatcher) { mutex.withLock { block() } }

    private fun begin(record: LibraryTransferRecord) {
        write(record)
        current = record
    }

    private suspend fun settle(): LibraryBackupOutcome.Interrupted? {
        val record = read() ?: return null
        stagedFiles.forEach(File::deleteRecursively)
        val backup = record.backup
        return if (backup == null) LibraryBackupOutcome.Interrupted(backupFile = null) else settle(backup)
    }

    private suspend fun settle(backup: LibraryTransferRecord.Backup): LibraryBackupOutcome.Interrupted? {
        val fate = backup.fate ?: settleDocument(backup)
        if (fate == null) {
            recordFile.delete()
        } else {
            try {
                write(LibraryTransferRecord(backup.copy(fate = fate)))
            } catch (_: IOException) {
                // The hiker is still told now; only a process that ends before they read it looks again.
            }
        }
        fileIo.releaseAccess(backup.uri)
        return fate?.let { LibraryBackupOutcome.Interrupted(InterruptedBackupFile(backup.name, it)) }
    }

    /** What became of the document of [backup], or `null` when the backup in it is whole after all. */
    private suspend fun settleDocument(backup: LibraryTransferRecord.Backup): InterruptedBackupFile.Fate? {
        if (!backup.opened) {
            val removedEmpty = fileIo.deleteIfEmpty(backup.uri)
            return when {
                // Opening it emptied it, and the process ended before that was on record.
                removedEmpty && backup.replacesFile -> InterruptedBackupFile.Fate.OLDER_FILE_LOST
                removedEmpty -> InterruptedBackupFile.Fate.REMOVED
                backup.replacesFile -> InterruptedBackupFile.Fate.OLDER_FILE_KEPT
                else -> InterruptedBackupFile.Fate.LEFT_BEHIND
            }
        }
        val found = fileIo.wholeBackup(backup.uri)
        val manifest = found.getOrNull()
        return when {
            manifest != null && manifest.createdAtEpochMillis >= backup.startedAtEpochMillis -> null
            // A cloud provider can drop an upload that broke off and keep the file it had.
            manifest != null -> InterruptedBackupFile.Fate.OLDER_FILE_KEPT
            // One that can't be read may be whole, so it is not ours to delete.
            found.isFailure || !fileIo.delete(backup.uri) -> InterruptedBackupFile.Fate.LEFT_BEHIND
            backup.replacesFile -> InterruptedBackupFile.Fate.OLDER_FILE_LOST
            else -> InterruptedBackupFile.Fate.REMOVED
        }
    }

    private fun read(): LibraryTransferRecord? = try {
        if (recordFile.isFile) LibraryTransferRecord.decodeOrNull(recordFile.readText()) else null
    } catch (_: IOException) {
        null
    }

    /** On disk before this returns, so that not even a restart of the phone loses it. */
    private fun write(record: LibraryTransferRecord) {
        val temporary = File(recordFile.parentFile, "${recordFile.name}.tmp")
        FileOutputStream(temporary).use { output ->
            output.write(record.encode().toByteArray())
            output.fd.sync()
        }
        Files.move(
            temporary.toPath(),
            recordFile.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
    }

    companion object {
        const val FILE_NAME = "library_transfer.json"
    }
}
