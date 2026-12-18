package app.openhikes.core.data

import android.annotation.SuppressLint
import android.content.Context
import android.database.SQLException
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.backup.LibraryArchiveLimits
import app.openhikes.core.common.backup.LibraryArchiveReadResult
import app.openhikes.core.common.backup.LibraryArchiveReader
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.model.LibraryBackupFailure
import app.openhikes.core.model.LibraryBackupOperation
import app.openhikes.core.model.LibraryBackupOutcome
import app.openhikes.core.model.LibraryBackupState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Whole-library backup and restore through a document the hiker picks, with no account and no
 * server. One operation runs at a time, in the application scope, so leaving Settings neither
 * cancels it nor leaves a half-written backup behind.
 */
interface LibraryBackupRepository {
    val state: StateFlow<LibraryBackupState>

    /** File name offered in the system save dialog, for example `OpenHikes Library 2026-12-14.zip`. */
    fun backupFileName(): String

    /** Starts writing the whole library to [uriString]; `false` if an operation is already running. */
    fun startBackup(uriString: String): Boolean

    /** Starts merging the backup at [uriString] into the library; `false` if an operation is already running. */
    fun startRestore(uriString: String): Boolean

    /** Returns a [LibraryBackupState.Finished] state to idle once the hiker has seen its outcome. */
    fun dismissOutcome()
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
    private val fileIo: LibraryArchiveFileIo,
    private val clock: OpenHikesClock,
    @ApplicationScope private val applicationScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
    private val libraryStorage: LibraryStorage = LibraryStorage.Durable
) : LibraryBackupRepository {
    private val stagingRoot = File(context.cacheDir, STAGING_DIR_NAME)
    private val titleWords = AndroidHikeTitleWords(context)
    private val busy = AtomicBoolean(false)

    /** Archive bounds enforced by both backup and restore; tests lower them to exercise limits. */
    internal var archiveLimits: LibraryArchiveLimits = LibraryArchiveLimits()
    private val mutableState = MutableStateFlow<LibraryBackupState>(LibraryBackupState.Idle)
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
    private val importer = LibraryArchiveImporter(
        database = database,
        hikeDao = hikeDao,
        trailPointDao = trailPointDao,
        hikeWalkDao = hikeWalkDao,
        hikePhotoDao = hikePhotoDao,
        localStateRepairer = HikeLocalStateRepairer(hikeDao, hikeLocalStateDao, ioDispatcher, defaultDispatcher),
        photoStore = photoStore,
        defaultDispatcher = defaultDispatcher
    )

    override val state: StateFlow<LibraryBackupState> = mutableState.asStateFlow()

    override fun backupFileName(): String {
        val date = DateTimeFormatter.ISO_LOCAL_DATE.format(clock.now().atZone(ZoneId.systemDefault()))
        return "OpenHikes Library $date.zip"
    }

    /**
     * Backup and restore run only on a library this launch opened on disk. On temporary storage
     * neither touches the library or the document beyond the empty file the save dialog made: a
     * backup of the stand-in written over a backup the hiker picked to replace would lose the real
     * one, and a restore keeps the archive's photo IDs, which name the very files the kept
     * library's photos are in, for a failed or deleted hike to take with it.
     */
    override fun startBackup(uriString: String): Boolean = launchExclusive(LibraryBackupOperation.BACK_UP) {
        if (libraryStorage.isDurable()) {
            backUp(uriString)
        } else {
            withContext(NonCancellable) { fileIo.deleteIfEmpty(uriString) }
            libraryUnavailable(LibraryBackupOperation.BACK_UP)
        }
    }

    override fun startRestore(uriString: String): Boolean = launchExclusive(LibraryBackupOperation.RESTORE) {
        if (libraryStorage.isDurable()) restore(uriString) else libraryUnavailable(LibraryBackupOperation.RESTORE)
    }

    private fun libraryUnavailable(operation: LibraryBackupOperation) =
        LibraryBackupOutcome.Failed(operation, LibraryBackupFailure.LIBRARY_UNAVAILABLE)

    override fun dismissOutcome() {
        mutableState.update { current ->
            if (current is LibraryBackupState.Finished) LibraryBackupState.Idle else current
        }
    }

    /**
     * Writes the whole library to [uriString]. A library that cannot fit within the bounds a restore
     * enforces is refused before the document is opened, so only the picker's still-empty file goes
     * and a backup the hiker chose to replace is kept; a backup that fails once writing has started
     * is deleted, never left truncated.
     */
    suspend fun backUp(uriString: String): LibraryBackupOutcome {
        var opened = false
        val outcome = try {
            val refused = withContext(ioDispatcher) { exporter.preflight() }
            if (refused != null) {
                LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, refused)
            } else {
                fileIo.write(uriString) { output ->
                    opened = true
                    exporter.export(output) { completed, total ->
                        report(LibraryBackupOperation.BACK_UP, completed, total)
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { discardBackup(uriString, opened) }
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: SQLException) {
            null
        } catch (_: SecurityException) {
            // The provider withdrew access to the picked document.
            null
        }
        if (outcome !is LibraryBackupOutcome.BackedUp) {
            withContext(NonCancellable) { discardBackup(uriString, opened) }
        }
        return outcome ?: LibraryBackupOutcome.Failed(LibraryBackupOperation.BACK_UP, LibraryBackupFailure.WRITE_FAILED)
    }

    private suspend fun discardBackup(uriString: String, opened: Boolean) {
        if (opened) fileIo.delete(uriString) else fileIo.deleteIfEmpty(uriString)
    }

    /**
     * Stages the backup at [uriString] within [LibraryArchiveLimits] (total bytes also capped by the
     * free space under the cache directory) and merges its hikes into the library.
     */
    suspend fun restore(uriString: String): LibraryBackupOutcome = withContext(ioDispatcher) {
        // A restore the process did not live to finish may have left staged files behind.
        stagingRoot.deleteRecursively()
        val stagingDir = File(stagingRoot, UUID.randomUUID().toString())
        try {
            if (!stagingDir.mkdirs()) throw IOException("Unable to stage the backup")
            val configured = archiveLimits
            val limits = configured.copy(maxTotalBytes = minOf(configured.maxTotalBytes, stagingBudgetBytes()))
            when (val read = readStaged(uriString, stagingDir, limits)) {
                is LibraryArchiveReadResult.Failure -> restoreFailure(read.reason)
                is LibraryArchiveReadResult.Staged -> mergeStaged(read, limits)
            }
        } catch (_: IOException) {
            restoreFailure(LibraryBackupFailure.UNREADABLE)
        } finally {
            withContext(NonCancellable) { stagingDir.deleteRecursively() }
        }
    }

    private suspend fun readStaged(
        uriString: String,
        stagingDir: File,
        limits: LibraryArchiveLimits
    ): LibraryArchiveReadResult = try {
        fileIo.read(uriString) { input -> LibraryArchiveReader.read(input, stagingDir, limits) }
    } catch (_: IOException) {
        LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE)
    } catch (_: SecurityException) {
        LibraryArchiveReadResult.Failure(LibraryBackupFailure.UNREADABLE)
    }

    private suspend fun mergeStaged(staged: LibraryArchiveReadResult.Staged, limits: LibraryArchiveLimits) = try {
        importer.restore(staged.hikes, limits, titleWords) { completed, total ->
            report(LibraryBackupOperation.RESTORE, completed, total)
        }
    } catch (_: IOException) {
        restoreFailure(LibraryBackupFailure.SAVE_FAILED)
    } catch (_: SQLException) {
        restoreFailure(LibraryBackupFailure.SAVE_FAILED)
    }

    private fun restoreFailure(reason: LibraryBackupFailure) =
        LibraryBackupOutcome.Failed(LibraryBackupOperation.RESTORE, reason)

    /**
     * Free space is a ceiling on what a zip may decompress to, not an allocation: the staged files
     * are deleted after the restore, so asking the system to clear other apps' caches would be wrong.
     */
    @SuppressLint("UsableSpace")
    private fun stagingBudgetBytes(): Long {
        val usable = stagingRoot.parentFile?.usableSpace ?: 0L
        return (usable - FREE_SPACE_RESERVE_BYTES).coerceIn(0L, LibraryArchiveLimits.STANDARD_MAX_TOTAL_BYTES)
    }

    private fun report(operation: LibraryBackupOperation, completed: Int, total: Int) {
        mutableState.value = LibraryBackupState.Running(operation, completedHikes = completed, totalHikes = total)
    }

    private fun launchExclusive(operation: LibraryBackupOperation, block: suspend () -> LibraryBackupOutcome): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        mutableState.value = LibraryBackupState.Running(operation)
        applicationScope.launch {
            try {
                mutableState.value = LibraryBackupState.Finished(block())
            } finally {
                busy.set(false)
                mutableState.update { current ->
                    if (current is LibraryBackupState.Running) LibraryBackupState.Idle else current
                }
            }
        }
        return true
    }

    private companion object {
        const val STAGING_DIR_NAME = "library_restore"
        const val FREE_SPACE_RESERVE_BYTES = 256L * 1024L * 1024L
    }
}
