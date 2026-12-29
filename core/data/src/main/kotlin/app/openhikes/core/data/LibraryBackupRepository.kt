package app.openhikes.core.data

import android.content.Context
import android.database.SQLException
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import app.openhikes.core.model.LibraryRecoveryState
import app.openhikes.core.model.RetainedLibraryState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Whole-library backup and restore through a document the hiker picks, with no account and no
 * server. One operation runs at a time, in the application scope, so leaving Settings does not
 * cancel it.
 *
 * Leaving OpenHikes can: nothing keeps the process running for a backup, so Android may pause it in
 * the background, and may end it. What that leaves unfinished is on record ([LibraryTransferJournal]),
 * and [checkUnfinished] says so at the next launch.
 */
interface LibraryBackupRepository {
    val state: StateFlow<LibraryBackupState>
    val recoveryState: StateFlow<LibraryRecoveryState>
    val retainedLibrary: StateFlow<RetainedLibraryState>

    /** File name offered in the system save dialog, for example `OpenHikes Library 2026-12-14.zip`. */
    fun backupFileName(): String

    /** Starts writing the whole library to [uriString]; `false` if an operation is already running. */
    fun startBackup(uriString: String): Boolean

    /** Starts merging the backup at [uriString] into the library; `false` if an operation is already running. */
    fun startRestore(uriString: String): Boolean

    /** Replaces confirmed corrupt storage with the verified backup; live this launch stays temporary. */
    fun startRecovery(uriString: String): Boolean

    /** Refreshes whether original files kept by recovery are available to remove. */
    suspend fun refreshRetainedLibrary()

    /**
     * Deletes only the originals kept by a completed recovery, and the map lines kept from earlier
     * launches, which may be of hikes that only the originals hold.
     */
    fun deleteRetainedLibrary()

    /**
     * Looks once per process for a backup or restore an earlier one did not live to finish, and
     * reports it as [LibraryBackupOutcome.Interrupted], at every launch until it is dismissed.
     */
    fun checkUnfinished()

    /** Returns a [LibraryBackupState.Finished] state to idle once the hiker has seen its outcome. */
    fun dismissOutcome()

    companion object {
        const val MIME_TYPE = "application/zip"

        /** Document providers label zip files inconsistently. */
        fun pickerTypes(): Array<String> = arrayOf(
            MIME_TYPE,
            "application/x-zip-compressed",
            "application/x-zip",
            "application/octet-stream"
        )
    }
}

@Singleton
@Suppress("LongParameterList")
internal class DefaultLibraryBackupRepository @Inject constructor(
    @ApplicationContext context: Context,
    database: OpenHikesDatabase,
    hikeDao: HikeDao,
    trailPointDao: TrailPointDao,
    hikeWalkDao: HikeWalkDao,
    hikePhotoDao: HikePhotoDao,
    hikeLocalStateDao: HikeLocalStateDao,
    photoStore: HikePhotoStore,
    fileIo: LibraryArchiveFileIo,
    private val clock: OpenHikesClock,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable,
    private val recoveryDatabases: OpenHikesDatabases? = null,
    private val keptLines: KeptLibraryLines? = null,
    routeCommits: TrailRouteCommits = TrailRouteCommits()
) : LibraryBackupRepository {
    private val restoreDirectory = File(context.cacheDir, "library_restore")
    private val stagedBackup = File(context.cacheDir, "library_backup.zip")
    private val restoreStaging = LibraryRestoreStaging(restoreDirectory, fileIo, ioDispatcher)
    private val journal = LibraryTransferJournal(
        recordFile = File(context.noBackupFilesDir, LibraryTransferJournal.FILE_NAME),
        stagedFiles = listOf(restoreDirectory, stagedBackup),
        libraryStorage = libraryStorage,
        ioDispatcher = ioDispatcher
    )
    private val titleWords = AndroidHikeTitleWords(context)
    private val busy = AtomicBoolean(false)

    /** Archive bounds enforced by both backup and restore; tests lower them to exercise limits. */
    internal var archiveLimits: LibraryArchiveLimits = LibraryArchiveLimits()
    private val mutableState = MutableStateFlow<LibraryBackupState>(LibraryBackupState.Idle)
    private val mutableRecovery = MutableStateFlow<LibraryRecoveryState>(LibraryRecoveryState.Idle)
    private val mutableRetainedLibrary = MutableStateFlow(RetainedLibraryState())
    private val exporter = LibraryArchiveExporter(
        database = database,
        hikeDao = hikeDao,
        trailPointDao = trailPointDao,
        hikeWalkDao = hikeWalkDao,
        hikePhotoDao = hikePhotoDao,
        photoStore = photoStore,
        clock = clock,
        defaultDispatcher = defaultDispatcher,
        limits = { archiveLimits }
    )
    internal val backupWriter = LibraryBackupWriter(exporter, fileIo, journal, stagedBackup, ioDispatcher)
    private val importer = LibraryArchiveImporter(
        routeCommits = routeCommits,
        database = database,
        recovering = false,
        hikeDao = hikeDao,
        trailPointDao = trailPointDao,
        hikeWalkDao = hikeWalkDao,
        hikePhotoDao = hikePhotoDao,
        localStateRepairer = HikeLocalStateRepairer(hikeDao, hikeLocalStateDao, ioDispatcher, defaultDispatcher),
        photoStore = photoStore,
        defaultDispatcher = defaultDispatcher
    )

    override val state: StateFlow<LibraryBackupState> = mutableState.asStateFlow()
    override val recoveryState: StateFlow<LibraryRecoveryState> = mutableRecovery.asStateFlow()
    override val retainedLibrary: StateFlow<RetainedLibraryState> = mutableRetainedLibrary.asStateFlow()

    override fun backupFileName(): String {
        val date = DateTimeFormatter.ISO_LOCAL_DATE.format(clock.now().atZone(ZoneId.systemDefault()))
        return "OpenHikes Library $date.zip"
    }

    /**
     * Backup and restore run only on a library this launch opened on disk. On temporary storage
     * neither touches the library or the document chosen in the save dialog. A
     * backup of the stand-in written over a backup the hiker picked to replace would lose the real
     * one, and a restore keeps the archive's photo IDs, which name the very files the kept
     * library's photos are in, for a failed or deleted hike to take with it.
     *
     * Nor does either start over an interruption the hiker has not been told of: its record would be
     * overwritten, and with it the only word of a cut-off file. That outcome is given instead, and
     * the picked document is left alone, as it may be that very file.
     */
    override fun startBackup(uriString: String): Boolean = launchExclusive(LibraryBackupOperation.BACK_UP) {
        if (libraryStorage.isDurable()) {
            journal.interruption() ?: backUp(uriString)
        } else {
            libraryUnavailable(LibraryBackupOperation.BACK_UP)
        }
    }

    override fun startRestore(uriString: String): Boolean = launchExclusive(LibraryBackupOperation.RESTORE) {
        if (libraryStorage.isDurable()) {
            journal.interruption() ?: restore(uriString)
        } else {
            libraryUnavailable(LibraryBackupOperation.RESTORE)
        }
    }

    override fun checkUnfinished() {
        applicationScope.launch {
            val interrupted = journal.interruption() ?: return@launch
            mutableState.compareAndSet(LibraryBackupState.Idle, LibraryBackupState.Finished(interrupted))
        }
    }

    override fun startRecovery(uriString: String): Boolean {
        if (mutableRecovery.value is LibraryRecoveryState.Ready || !busy.compareAndSet(false, true)) return false
        mutableRecovery.value = LibraryRecoveryState.Restoring
        applicationScope.launch {
            try {
                val result = recover(uriString)
                refreshRetainedLibrary()
                mutableRecovery.value = result
            } finally {
                mutableRecovery.update { current ->
                    if (current == LibraryRecoveryState.Restoring) LibraryRecoveryState.Idle else current
                }
                busy.set(false)
            }
        }
        return true
    }

    override suspend fun refreshRetainedLibrary() = withContext(ioDispatcher) {
        val hasFiles = recoveryDatabases?.recovery?.hasRetainedLibrary() == true
        mutableRetainedLibrary.update { it.copy(hasFiles = hasFiles) }
    }

    override fun deleteRetainedLibrary() {
        val recovery = recoveryDatabases?.recovery ?: return
        if (!busy.compareAndSet(false, true)) return
        mutableRetainedLibrary.update { it.copy(isDeleting = true, deleteFailed = false) }
        applicationScope.launch {
            try {
                withContext(ioDispatcher) {
                    // The lines first: Settings offers to try again only while there are originals.
                    val deleted = keptLines?.deleteAll() != false && recovery.deleteRetainedLibraries()
                    mutableRetainedLibrary.value = RetainedLibraryState(
                        hasFiles = recovery.hasRetainedLibrary(),
                        deleteFailed = !deleted
                    )
                }
            } finally {
                mutableRetainedLibrary.update { it.copy(isDeleting = false) }
                busy.set(false)
            }
        }
    }

    private fun libraryUnavailable(operation: LibraryBackupOperation) =
        LibraryBackupOutcome.Failed(operation, LibraryBackupFailure.LIBRARY_UNAVAILABLE)

    override fun dismissOutcome() {
        val dismissed = mutableState.getAndUpdate { current ->
            if (current is LibraryBackupState.Finished) LibraryBackupState.Idle else current
        }
        if ((dismissed as? LibraryBackupState.Finished)?.outcome is LibraryBackupOutcome.Interrupted) {
            applicationScope.launch { journal.told() }
        }
    }

    /** Writes the whole library to [uriString]; see [LibraryBackupWriter]. */
    suspend fun backUp(uriString: String): LibraryBackupOutcome = backupWriter.write(uriString) { completed, total ->
        report(LibraryBackupOperation.BACK_UP, completed, total)
    }

    /**
     * Stages the backup at [uriString] within [LibraryArchiveLimits] (total bytes also capped by the
     * free space under the cache directory) and merges its hikes into the library.
     */
    suspend fun restore(uriString: String): LibraryBackupOutcome = try {
        journal.record(backupFile = null)
        restoreStaging.read(uriString, archiveLimits, ::restoreFailure) { staged, limits ->
            try {
                importer.restore(staged.hikes, limits, titleWords) { completed, total ->
                    report(LibraryBackupOperation.RESTORE, completed, total)
                }
            } catch (_: IOException) {
                restoreFailure(LibraryBackupFailure.SAVE_FAILED)
            } catch (_: SQLException) {
                restoreFailure(LibraryBackupFailure.SAVE_FAILED)
            }
        }
    } catch (_: IOException) {
        // The phone has no room even for the record of a restore.
        restoreFailure(LibraryBackupFailure.SAVE_FAILED)
    } finally {
        withContext(NonCancellable) { journal.strikeOff() }
    }

    private suspend fun recover(uriString: String): LibraryRecoveryState {
        val recovery = recoveryDatabases?.recovery
        if (recovery == null || !libraryStorage.canRecoverCorruption()) {
            return LibraryRecoveryState.Failed(LibraryBackupFailure.LIBRARY_UNAVAILABLE)
        }
        // Clears what an earlier process staged, before this stages in the same place.
        journal.interruption()
        return restoreStaging.read(uriString, archiveLimits, LibraryRecoveryState::Failed) { staged, limits ->
            try {
                recovery.withStage { stage ->
                    val database = stage.databases.portable
                    val hikes = database.hikeDao()
                    val importer = LibraryArchiveImporter(
                        database = database,
                        recovering = true,
                        hikeDao = hikes,
                        trailPointDao = database.trailPointDao(),
                        hikeWalkDao = database.hikeWalkDao(),
                        hikePhotoDao = database.hikePhotoDao(),
                        localStateRepairer = HikeLocalStateRepairer(
                            hikes,
                            stage.databases.local.hikeLocalStateDao(),
                            ioDispatcher,
                            defaultDispatcher
                        ),
                        photoStore = DiskHikePhotoStore(stage.photoDirectory, ioDispatcher, defaultDispatcher),
                        defaultDispatcher = defaultDispatcher
                    )
                    val outcome = importer.restore(staged.hikes, limits, titleWords) { _, _ -> }
                    // Ordinary restore can skip an unreadable record. Recovery replaces the active
                    // library, so require a readable archive with at least one usable hike.
                    if (outcome.unreadableCount > 0 || outcome.restoredHikeCount + outcome.alreadyPresentCount == 0) {
                        LibraryRecoveryState.Failed(LibraryBackupFailure.UNREADABLE)
                    } else {
                        currentCoroutineContext().ensureActive()
                        withContext(NonCancellable) {
                            stage.install()
                            LibraryRecoveryState.Ready(outcome)
                        }
                    }
                }
            } catch (_: IOException) {
                LibraryRecoveryState.Failed(LibraryBackupFailure.SAVE_FAILED)
            } catch (_: SQLException) {
                LibraryRecoveryState.Failed(LibraryBackupFailure.SAVE_FAILED)
            }
        }
    }

    private fun restoreFailure(reason: LibraryBackupFailure) =
        LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, reason)

    private fun report(operation: LibraryBackupOperation, completed: Int, total: Int?) {
        mutableState.value = LibraryBackupState.Running(operation, completedHikes = completed, totalHikes = total)
    }

    /**
     * [busy] and [mutableState] change together: whoever sees an operation finished can start the
     * next, and the state of that one is not replaced by the outcome before it.
     */
    private fun launchExclusive(operation: LibraryBackupOperation, block: suspend () -> LibraryBackupOutcome): Boolean {
        synchronized(busy) {
            if (!busy.compareAndSet(false, true)) return false
            mutableState.value = LibraryBackupState.Running(operation)
        }
        applicationScope.launch {
            var ended: LibraryBackupState = LibraryBackupState.Idle
            try {
                ended = LibraryBackupState.Finished(block())
            } finally {
                synchronized(busy) {
                    busy.set(false)
                    mutableState.value = ended
                }
            }
        }
        return true
    }
}
