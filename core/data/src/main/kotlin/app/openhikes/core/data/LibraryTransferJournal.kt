package app.openhikes.core.data

import android.net.Uri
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
 * What an unfinished backup left is only ever removed while it is empty and was before ([leftEmpty]);
 * any other file is left alone and named to the hiker. Nor is one removed that begins as this very
 * backup does: a folder the hiker keeps in step with another device can put that device's whole
 * backup, which goes by the same name on the same day, in its place between the look and the
 * removal. A partial file too many is a nuisance, and a backup too few cannot be undone.
 *
 * What was found stays on record until the hiker dismisses it ([told]), so a launch that ends before
 * they see it does not lose it. A launch on temporary storage leaves the record and the document for
 * a later one: with the library out of reach, even a cut-off backup may be worth something.
 *
 * A document's provider can take long to answer, so it is never asked anything under [mutex], which
 * a new transfer needs. [syncDirectory] is called after every change to which files there are; tests
 * watch it.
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

    /** What [recordFile] holds, or was to hold when the phone had no room for it. */
    private var current: LibraryTransferRecord? = null

    /**
     * The transfer an earlier process left unfinished, until the hiker has been [told]; no transfer
     * may [begin][beginBackup] before that. Before [cleanUp] is done it says what the record alone
     * can: that holds whatever the cleanup finds.
     */
    suspend fun interruption(): LibraryBackupOutcome.Interrupted? = locked {
        lookOnce()
        untold
    }

    /** The [interruption], after a look at its document, which is removed if nothing was written to it. */
    suspend fun cleanUp(): LibraryBackupOutcome.Interrupted? {
        interruption()
        val backup = locked { current?.backup?.takeIf { untold != null && it.fate == null } }
        val file = backup?.let { settle(it) }
        return locked {
            if (file != null && current?.backup === backup) {
                untold = LibraryBackupOutcome.Interrupted(file)
                try {
                    record(LibraryTransferRecord(backup.copy(name = file.name, fate = file.fate)))
                } catch (_: IOException) {
                    // The hiker is still told now; only a process that ends before they read it looks again.
                }
                fileIo.releaseAccess()
            }
            untold
        }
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
     * Puts the backup to [uriString] on record and answers whether the document may already hold
     * something. Throws [IOException] when it cannot be written down, and so must not start.
     */
    suspend fun beginBackup(uriString: String): Boolean {
        // On record before its provider is asked, which can take as long as a download.
        val backup = LibraryTransferRecord.Backup(uri = uriString)
        locked {
            record(LibraryTransferRecord(backup))
            fileIo.keepAccess(uriString)
        }
        val document = fileIo.describe(uriString, bySize = true)
        val replacesFile = when (document.contents) {
            Contents.NOTHING -> false
            Contents.SOMETHING -> true
            Contents.UNKNOWN -> null
        }
        locked { record(LibraryTransferRecord(backup.copy(name = document.name, replacesFile = replacesFile))) }
        return replacesFile != false
    }

    /** The backup under way goes on to [stage] once this returns. */
    suspend fun reached(stage: Stage) = locked {
        val backup = checkNotNull(current?.backup) { "No backup is under way" }
        record(LibraryTransferRecord(backup.copy(stage = stage)))
    }

    /**
     * The transfer under way has its outcome. A backup that failed is cleaned up after, and the
     * answer is what its file is called if the backup may have left that incomplete.
     */
    suspend fun end(backupFailed: Boolean = false): String? {
        val backup = locked { current?.backup }
        val leftover = if (backupFailed) backup?.let { settle(it) } else null
        locked { strikeOff() }
        return leftover?.takeIf { it.fate == Fate.MAY_BE_INCOMPLETE && backup?.stage != Stage.PICKED }?.name
    }

    /**
     * Removes the empty file the save dialog made at [uriString] for a backup that does not start,
     * but not the one an interrupted backup left: that may be empty because the backup emptied it,
     * and its provider may still have what it held before.
     */
    suspend fun removePlaceholder(uriString: String) {
        // Read again: a launch on temporary storage has not looked at the record.
        val left = locked { read()?.backup?.takeIf { it.fate != Fate.REMOVED } }
        if (uriString != left?.uri) fileIo.deleteIfEmpty(uriString)
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(ioDispatcher) { mutex.withLock { block() } }

    private suspend fun lookOnce() {
        if (hasLooked) return
        hasLooked = true
        if (!libraryStorage.isDurable()) return
        current = read()
        untold = current?.let { record ->
            stagedFiles.forEach(File::deleteRecursively)
            LibraryBackupOutcome.Interrupted(record.backup?.let(::asRecorded))
        }
        // Also without a record: the process may have ended between striking off and letting go.
        val isForCleanUp = untold?.backupFile != null && current?.backup?.fate == null
        if (!isForCleanUp) fileIo.releaseAccess()
    }

    /** Looks what became of the document of [backup], and removes it if the backup left it as empty as it was. */
    private suspend fun settle(backup: LibraryTransferRecord.Backup): InterruptedBackupFile {
        // Only opening it can have made the size its provider lists untrue.
        val document = fileIo.describe(backup.uri, bySize = backup.stage != Stage.OPENING)
        return InterruptedBackupFile(
            name = document.name ?: backup.name ?: nameIn(backup.uri),
            fate = when {
                backup.leftUntouched(document.contents) -> Fate.OLDER_FILE_KEPT
                // Off the record, the hiker was told, and may be backing up to the same document again.
                backup.leftEmpty(document.contents) &&
                    locked { current?.backup === backup } &&
                    fileIo.delete(backup.uri) -> Fate.REMOVED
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

    private suspend fun strikeOff() {
        current = null
        recordFile.delete()
        recordFile.parentFile?.let(syncDirectory)
        // A process that ends right here still has access and no record of it: see [lookOnce].
        fileIo.releaseAccess()
    }

    companion object {
        const val FILE_NAME = "library_transfer.json"
    }
}

/** What became of the document of [backup] as far as the record says. */
private fun asRecorded(backup: LibraryTransferRecord.Backup) = InterruptedBackupFile(
    name = backup.name ?: nameIn(backup.uri),
    fate = backup.fate ?: if (backup.stage == Stage.PICKED && backup.replacesFile == true) {
        Fate.OLDER_FILE_KEPT
    } else {
        Fate.MAY_BE_INCOMPLETE
    }
)

/** Whether the document still holds what it held before the backup, given its [contents] now. */
private fun LibraryTransferRecord.Backup.leftUntouched(contents: Contents): Boolean = when (stage) {
    Stage.PICKED -> replacesFile == true || contents == Contents.SOMETHING
    Stage.OPENING -> contents == Contents.SOMETHING
    Stage.WRITING -> false
}

/**
 * Whether the document is as empty as it was before the backup, given its [contents] now. One that
 * opening may have emptied is not: a cloud provider may yet go back to the older file, or offer it
 * among the document's versions.
 */
private fun LibraryTransferRecord.Backup.leftEmpty(contents: Contents): Boolean = when (stage) {
    Stage.PICKED -> contents == Contents.NOTHING
    Stage.OPENING -> contents == Contents.NOTHING && replacesFile == false
    Stage.WRITING -> false
}

/** The last resort for a document its provider never named: what it is called in its address. */
private fun nameIn(uriString: String): String = Uri.decode(uriString).substringAfterLast('/')
