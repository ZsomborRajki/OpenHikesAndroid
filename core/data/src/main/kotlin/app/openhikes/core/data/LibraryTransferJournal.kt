package app.openhikes.core.data

import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.common.storage.syncDirectory
import app.openhikes.core.model.InterruptedBackupFile
import app.openhikes.core.model.LibraryBackupOutcome.Interrupted
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Tells the next launch of a library backup or restore the process did not live to finish. Android
 * can end the app, or the phone restart, without any code here running, so what that launch is to say
 * is written to [recordFile] beforehand, and struck off once the transfer has its outcome.
 *
 * That launch touches no document. What is at the picked address by then may no longer be what this
 * app left there: a folder the hiker keeps in step with another device can hold that device's whole
 * backup, which goes by the same name on the same day. So a cut-off file is only named to the
 * hiker, and nothing is claimed of it that the record does not prove.
 *
 * The record stays until the hiker dismisses the message ([told]), so a launch that ends before they
 * see it does not lose it. A launch on temporary storage leaves it for a later one: the library
 * cannot be backed up again before that.
 */
internal class LibraryTransferJournal(
    private val recordFile: File,
    private val stagedFiles: List<File>,
    private val libraryStorage: LibraryStorage,
    private val ioDispatcher: CoroutineDispatcher,
    private val syncDirectory: (File) -> Unit = ::syncDirectory
) {
    private val mutex = Mutex()
    private var hasLooked = false
    private var untold: Interrupted? = null

    /**
     * What an earlier process left unfinished, until [told]. No transfer may start before that: it
     * would write over the record. Asked first, this clears what that process staged, whatever the
     * storage, so nothing may be staged before that either.
     */
    suspend fun interruption(): Interrupted? = locked {
        if (!hasLooked) {
            hasLooked = true
            stagedFiles.forEach(File::deleteRecursively)
            untold = if (libraryStorage.isDurable()) read() else null
        }
        untold
    }

    /** The hiker was told of the [interruption]. One told of twice must not strike off a transfer begun since. */
    suspend fun told() = locked { if (untold != null) remove() }

    /**
     * Puts a backup to [backupFile] on record, or with `null` a restore. Throws [IOException] when it
     * cannot be written down, and so must not go on.
     */
    suspend fun record(backupFile: InterruptedBackupFile?) = locked {
        val temporary = File(recordFile.parentFile, "${recordFile.name}.tmp")
        FileOutputStream(temporary).use { output ->
            output.write(Json.encodeToString(Interrupted.serializer(), Interrupted(backupFile)).toByteArray())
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

    /** The transfer has its outcome. */
    suspend fun strikeOff() = locked { remove() }

    private fun remove() {
        untold = null
        recordFile.delete()
        recordFile.parentFile?.let(syncDirectory)
    }

    private fun read(): Interrupted? = try {
        if (recordFile.isFile) Json.decodeFromString(Interrupted.serializer(), recordFile.readText()) else null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        // Not a record. A SerializationException is one too.
        null
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(ioDispatcher) { mutex.withLock { block() } }

    companion object {
        const val FILE_NAME = "library_transfer.json"
    }
}
