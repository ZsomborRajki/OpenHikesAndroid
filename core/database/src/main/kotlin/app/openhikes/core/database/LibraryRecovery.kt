package app.openhikes.core.database

import androidx.room.withTransaction
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.common.sync.DriveVersion
import app.openhikes.core.common.sync.HikePart
import app.openhikes.core.database.dao.DriveCheckpointDao
import app.openhikes.core.database.entity.DriveCheckpointEntity
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * Access to on-device recovery files. The backup repository serializes all operations and calls
 * this off the main thread. The production library remains temporary until the next process.
 */
class LibraryRecovery internal constructor(
    private val files: LibraryRecoveryFiles,
    private val opening: LibraryOpening,
    private val openStage: () -> OpenHikesDatabases
) {
    @Volatile
    private var installed = false

    internal fun canRecover(): Boolean = !installed && opening.outcome().canRecoverCorruption

    /** Call only after a chosen backup has passed archive reading and bounds checks. */
    suspend fun <T> withStage(restore: suspend (StagedLibraryRecovery) -> T): T {
        if (!canRecover()) throw IOException("Backup recovery is unavailable for this launch")
        val original = opening.outcome()
        return prepareFiles(original).use { stage ->
            if (!stage.databases.storage.isDurable()) throw IOException("Unable to open the recovery stage")
            if (original.localOpened) prepareHealthyLocalCopy(stage.databases.local)
            restore(stage)
        }
    }

    private fun prepareFiles(original: LibraryOpenResult): StagedLibraryRecovery = try {
        files.prepare(keepPortable = original.portableOpened, keepLocal = original.localOpened)
        StagedLibraryRecovery(openStage(), files) { installed = true }
    } catch (failure: IOException) {
        files.rollBackInterrupted()
        throw failure
    }

    private suspend fun prepareHealthyLocalCopy(local: OpenHikesLocalDatabase) = local.withTransaction {
        // Trail Maker drawings and recent stops stand on their own. Hike state was tied to the
        // damaged trail lines and must be rebuilt from the restored ones.
        local.hikeLocalStateDao().clearForRecovery()
        local.driveCheckpointDao().retainSyncWitnesses()
        // Retain links for later edits and deletions. A historical backup cannot settle a write
        // or removal owed for the old library, so recovery itself sends nothing to Health Connect.
        local.healthConnectExportDao().clearOwedForRecovery()
    }

    // A missing listing must not turn a historical copy into a first upload. Strip
    // confirmed checkpoints so neither the immutable-file shortcut nor a legacy
    // restore can mistake them for agreements with the replacement library.
    private suspend fun DriveCheckpointDao.retainSyncWitnesses() {
        suspend fun retain(checkpoint: DriveCheckpointEntity, pull: Boolean = false) {
            val version = try {
                DriveVersion.decode(checkpoint.versionJson)
            } catch (_: IllegalArgumentException) {
                // SQLite can be healthy even when one version is unreadable. Keep the
                // original bytes as a barrier to first upload until a verified pull.
                null
            }
            // A prepared pull is newer, but an unreadable one cannot replace usable evidence.
            if (pull && version == null && forAccount(checkpoint.accountId).any { it.hikeId == checkpoint.hikeId }) {
                return
            }
            // An initial send can fail on either side of creation. Preserve its exact
            // writer and the nonempty token distinguishing it from a stripped witness.
            // Its empty file ID still forces a read when a file appears.
            val provisional = checkpoint.fileId.isEmpty() && checkpoint.revision.isNotEmpty()
            val firstWrite = version?.clock?.values?.singleOrNull() == 1L &&
                version.parts.size == HikePart.entries.size
            val retry = !pull && provisional && firstWrite
            save(if (retry) checkpoint else checkpoint.copy(revision = "", fileId = ""))
        }

        for (account in accounts()) {
            val previous = forAccount(account)
            clearForRecovery(account)
            for (checkpoint in previous) retain(checkpoint)
        }
        for ((checkpoint) in pending()) retain(checkpoint, pull = true)
        clearPendingForRecovery()
    }

    fun hasRetainedLibrary(): Boolean = files.hasRetainedLibrary()

    fun deleteRetainedLibraries(): Boolean = files.deleteRetainedLibraries()
}

/** Replaces the live files only once the archive importer has completed and the new pair is sound. */
class StagedLibraryRecovery internal constructor(
    val databases: OpenHikesDatabases,
    private val files: LibraryRecoveryFiles,
    private val onInstalled: () -> Unit
) : Closeable {
    private var stageClosed = false

    val photoDirectory: File
        get() = files.photos

    suspend fun install() {
        if (!databases.storage.isDurable()) throw IOException("Unable to open the restored library")
        validateAndCloseStage()
        files.install()
        onInstalled()
    }

    private fun validateAndCloseStage() {
        for (database in listOf(databases.portable, databases.local)) {
            database.openHelper.writableDatabase.query("PRAGMA quick_check").use { result ->
                if (!result.moveToFirst() || result.getString(0) != "ok") {
                    throw IOException("The restored library did not pass its integrity check")
                }
            }
        }
        // Closing the last helper checkpoints SQLite's log. Never install a main database that
        // still needs one of its staged sidecars to be read.
        closeDatabases()
        for (main in listOf(files.portable, files.local)) {
            if (File(main.path + "-wal").length() > 0L || File(main.path + "-journal").length() > 0L) {
                throw IOException("SQLite did not checkpoint the restored library")
            }
        }
    }

    override fun close() {
        try {
            closeDatabases()
        } finally {
            files.rollBackInterrupted()
        }
    }

    private fun closeDatabases() {
        if (stageClosed) return
        databases.portable.close()
        databases.local.close()
        stageClosed = true
    }
}
