package app.openhikes.core.data

import app.openhikes.core.common.backup.LibraryTransferRecord
import app.openhikes.core.common.backup.LibraryTransferRecord.Stage
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.common.storage.syncDirectory
import app.openhikes.core.data.PickedArchiveDocument.Contents
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.InterruptedBackupFile.Fate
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
 * A file is only ever removed when it is sure to hold nothing but the beginning of this very backup
 * ([settle]); any other is left alone and named to the hiker. A partial file too many is a nuisance,
 * and a backup too few cannot be undone.
 *
 * What was found stays on record until the hiker dismisses it ([told]), so a launch that ends before
 * they see it does not lose it. A launch on temporary storage leaves the record and the document for
 * a later one: with the library out of reach, even a cut-off backup may be worth something.
 *
 * [syncDirectory] is called after every change to which files there are; tests watch it.
 */
internal class LibraryTransferJournal(
    private val recordFile: File,
    private val stagedFiles: List<File>,
    private val fileIo: LibraryArchiveFileIo,
    private val libraryStorage: LibraryStorage,
    private val ioDispatcher: CoroutineDispatcher,
    private val syncDirectory: (File) -> Unit = ::syncDirectory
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
            if (libraryStorage.isDurable()) untold = cleanUp()
        }
        untold
    }

    /** Forgets the [interruption] the hiker has read. */
    suspend fun told() = locked {
        if (untold != null) {
            untold = null
            strikeOff()
        }
    }

    /** Throws [IOException] when the restore cannot be written down, and so must not start. */
    suspend fun beginRestore() = locked { record(LibraryTransferRecord()) }

    /**
     * Puts the backup made at [createdAtEpochMillis] on record and answers whether the document at
     * [uriString] already holds something, as far as anyone can say. Throws [IOException] when it
     * cannot be written down, and so must not start.
     */
    suspend fun beginBackup(uriString: String, createdAtEpochMillis: Long): Boolean = locked {
        // On record before its provider is asked, which can take as long as a download.
        val backup = LibraryTransferRecord.Backup(uri = uriString, createdAtEpochMillis = createdAtEpochMillis)
        record(LibraryTransferRecord(backup))
        fileIo.keepAccess(uriString)
        val document = fileIo.describe(uriString)
        val replacesFile = document.contents != Contents.Nothing
        record(LibraryTransferRecord(backup.copy(name = document.name, replacesFile = replacesFile)))
        replacesFile
    }

    /** The backup under way goes on to [stage] once this returns. */
    suspend fun reached(stage: Stage) = locked {
        val backup = checkNotNull(current?.backup) { "No backup is under way" }
        record(LibraryTransferRecord(backup.copy(stage = stage)))
    }

    /**
     * The transfer under way has its outcome. A backup that failed is cleaned up after, and the
     * answer is what its file is called if that may have been left incomplete.
     */
    suspend fun end(backupFailed: Boolean = false): String? = locked {
        val leftover = if (backupFailed) current?.backup?.let { settle(it) } else null
        current = null
        strikeOff()
        // A process that ends right here still has access and no record of it: see [cleanUp].
        fileIo.releaseAccess()
        leftover?.takeIf { it.fate == Fate.MAY_BE_INCOMPLETE }?.name
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(ioDispatcher) { mutex.withLock { block() } }

    private suspend fun cleanUp(): LibraryBackupOutcome.Interrupted? {
        val record = read()
        if (record != null) stagedFiles.forEach(File::deleteRecursively)
        val file = record?.backup?.let { backup ->
            backup.fate?.let { InterruptedBackupFile(name = backup.name.orEmpty(), fate = it) }
                ?: settle(backup).also { keepUntilTold(backup, it) }
        }
        // Also without a record: the process may have ended between striking off and letting go.
        fileIo.releaseAccess()
        return record?.let { LibraryBackupOutcome.Interrupted(file) }
    }

    private fun keepUntilTold(backup: LibraryTransferRecord.Backup, file: InterruptedBackupFile) {
        try {
            write(LibraryTransferRecord(backup.copy(name = file.name, fate = file.fate)))
        } catch (_: IOException) {
            // The hiker is still told now; only a process that ends before they read it looks again.
        }
    }

    /**
     * Removes the document of [backup] if it is sure to hold nothing worth keeping: it was empty
     * when the backup began, and now it is empty again or begins as this backup does, whose end was
     * never written. A document that held something before is the hiker's own and never removed,
     * whatever it holds now: a cloud provider may yet go back to the older file, or offer it among
     * the document's versions.
     */
    private suspend fun settle(backup: LibraryTransferRecord.Backup): InterruptedBackupFile {
        val document = fileIo.describe(backup.uri)
        val contents = document.contents
        val isUntouched = when (backup.stage) {
            Stage.PICKED -> backup.replacesFile == true || contents is Contents.Bytes
            // Opening empties a document, so only one that still holds something was left as it was.
            Stage.OPENING -> contents is Contents.Bytes
            Stage.WRITING, Stage.FINISHING -> false
        }
        val isOnlyItsBeginning = backup.stage != Stage.FINISHING &&
            when (contents) {
                Contents.Nothing -> backup.replacesFile != true
                is Contents.Bytes ->
                    backup.replacesFile == false && contents.backupCreatedAtEpochMillis == backup.createdAtEpochMillis
                Contents.Unknown -> false
            }
        return InterruptedBackupFile(
            name = backup.name ?: document.name,
            fate = when {
                isUntouched -> Fate.OLDER_FILE_KEPT
                isOnlyItsBeginning && fileIo.delete(backup.uri) -> Fate.REMOVED
                else -> Fate.MAY_BE_INCOMPLETE
            }
        )
    }

    private fun record(record: LibraryTransferRecord) {
        // First, so that a record the phone has no room for is still cleaned up after.
        current = record
        write(record)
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
        recordFile.parentFile?.let(syncDirectory)
    }

    private fun strikeOff() {
        recordFile.delete()
        recordFile.parentFile?.let(syncDirectory)
    }

    companion object {
        const val FILE_NAME = "library_transfer.json"
    }
}
